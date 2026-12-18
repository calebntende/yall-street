// Non-destructive post-deployment smoke test. Requires Node >= 22 (global fetch and WebSocket).
//   SITE_URL=https://... EXPECTED_SHA=<sha> SMOKE_USERNAME=... SMOKE_PASSWORD=... node scripts/smoke-test-aws.mjs
// It only reads: it logs in as an existing user, reads the profile, listens to the price stream, then logs out
// (revoking only its own token). It never registers users, places orders or writes to the database.
const SITE = (process.env.SITE_URL || '').replace(/\/+$/, '');
const EXPECTED_SHA = process.env.EXPECTED_SHA || '';
const EXPECTED_BRANCH = process.env.EXPECTED_BRANCH || '';
// Text compiled into the order-ticket card selector (see order-ticket.html); absent from the old segmented-button build.
const UI_MARKERS = ['Execute at the best available market price.', 'Execute at your specified price or better.'];
const USER = process.env.SMOKE_USERNAME;
const PASS = process.env.SMOKE_PASSWORD;
const SYMBOL = process.env.SMOKE_PRICE_SYMBOL || 'AAPL';
const PRICE_TIMEOUT_MS = Number(process.env.SMOKE_PRICE_TIMEOUT_MS || 60000);
// SMOKE_PHASE=preflight verifies the infrastructure only (reachability, auth, WebSocket security and connectivity). Checks
// that assert the identity or behaviour of the release (cache headers, version, UI parity, backend version, tick flow)
// are still run but are reported as SKIP, so an outdated deployment cannot block the deployment that fixes it.
// SMOKE_PHASE=release (default) is the strict post-deployment gate.
const PHASE = process.env.SMOKE_PHASE || 'release';
if (!['preflight', 'release'].includes(PHASE)) { console.error(`Unknown SMOKE_PHASE "${PHASE}".`); process.exit(2); }
const PREFLIGHT = PHASE === 'preflight';
let frontendRelease;

if (!SITE || !USER || !PASS) {
  console.error('SITE_URL, SMOKE_USERNAME and SMOKE_PASSWORD are required.');
  process.exit(2);
}

const sleep = ms => new Promise(r => setTimeout(r, ms));
let failures = 0;
const ok = name => console.log(`PASS  ${name}`);
const fail = (name, err) => { failures++; console.error(`FAIL  ${name}: ${err?.message || err}`); };

// A step may return { skip: 'reason' } to be reported as SKIP, which does not count as a failure.
async function step(name, fn) {
  try {
    const v = await fn();
    if (v && typeof v === 'object' && v.skip) console.log(`SKIP  ${name}: ${v.skip}`); else ok(name);
    return v;
  } catch (e) { fail(name, e); return undefined; }
}

// Release-gating step: fatal after deployment, informational before it.
async function releaseStep(name, fn) {
  if (!PREFLIGHT) return step(name, fn);
  try {
    const v = await fn();
    if (v && typeof v === 'object' && v.skip) console.log(`SKIP  ${name}: ${v.skip}`); else ok(name);
    return v;
  } catch (e) {
    console.log(`SKIP  ${name}: pre-deployment, informational only: ${e?.message || e}`);
    return undefined;
  }
}

async function retry(fn, { attempts, delayMs }) {
  let last;
  for (let i = 0; i < attempts; i++) {
    try { return await fn(); } catch (e) { last = e; await sleep(delayMs); }
  }
  throw last;
}

function assert(cond, msg) { if (!cond) throw new Error(msg); }

async function get(path, init = {}) {
  const sep = path.includes('?') ? '&' : '?';
  return fetch(`${SITE}${path}${init.noBust ? '' : `${sep}_=${Date.now()}`}`, { ...init, signal: AbortSignal.timeout(15000) });
}

// ---- STOMP over WebSocket -------------------------------------------------------------------------------------
function frame(command, headers = {}, body = '') {
  const lines = [command, ...Object.entries(headers).map(([k, v]) => `${k}:${v}`), '', body];
  return lines.join('\n') + '\0';
}
function parseFrames(text) {
  return text.split('\0').filter(s => s.trim()).map(raw => {
    const [head, ...rest] = raw.replace(/^\n+/, '').split('\n\n');
    const [command, ...hdr] = head.split('\n');
    return { command: command.trim(), headers: Object.fromEntries(hdr.map(l => [l.slice(0, l.indexOf(':')), l.slice(l.indexOf(':') + 1)])), body: rest.join('\n\n') };
  });
}
function openStomp(headers) {
  const wsUrl = SITE.replace(/^http/, 'ws') + '/ws';
  const ws = new WebSocket(wsUrl, ['v12.stomp']);
  const listeners = new Set();
  ws.addEventListener('message', ev => {
    for (const f of parseFrames(String(ev.data))) listeners.forEach(l => l(f));
  });
  const next = (pred, timeoutMs) => new Promise((resolve, reject) => {
    const timer = setTimeout(() => { listeners.delete(l); reject(new Error('timed out waiting for STOMP frame')); }, timeoutMs);
    const l = f => { if (pred(f)) { clearTimeout(timer); listeners.delete(l); resolve(f); } };
    listeners.add(l);
  });
  const opened = new Promise((resolve, reject) => {
    ws.addEventListener('open', resolve);
    ws.addEventListener('error', () => reject(new Error('WebSocket failed to open')));
  });
  return { ws, next, opened, listeners, connect: () => ws.send(frame('CONNECT', { 'accept-version': '1.2', host: new URL(SITE).host, 'heart-beat': '0,0', ...headers })) };
}

async function main() {
  console.log(`Smoke testing ${SITE}, expecting release ${EXPECTED_SHA || '(any)'}`);

  // 1. Frontend availability and cache headers
  await step('frontend: index.html is served', async () => {
    const res = await retry(async () => { const r = await get('/'); assert(r.status === 200, `HTTP ${r.status}`); return r; }, { attempts: 12, delayMs: 5000 });
    assert((res.headers.get('content-type') || '').includes('text/html'), 'not HTML');
    const html = await res.text();
    const m = html.match(/<script[^>]+src="([^"]+\.js)"/);
    assert(m, 'index.html references no script bundle');
    const bundle = await get(m[1].startsWith('/') ? m[1] : `/${m[1]}`, { noBust: true });
    assert(bundle.status === 200, `bundle ${m[1]} HTTP ${bundle.status}`);
    assert(!/<!doctype html/i.test((await bundle.text()).slice(0, 200)), 'bundle URL returned HTML');
  });
  // Cache-Control is checked on the response CloudFront returns (not just what S3 stores), without a cache-busting query.
  await releaseStep('frontend: index.html revalidates, hashed bundles are immutable', async () => {
    const res = await get('/', { noBust: true });
    const cc = res.headers.get('cache-control') || '';
    assert(/no-cache|no-store|max-age=0/.test(cc), `index.html Cache-Control must force revalidation, got "${cc}"`);
    const m = (await res.text()).match(/<script[^>]+src="([^"]+\.js)"/);
    assert(m, 'index.html references no script bundle');
    const bundle = await get(m[1].startsWith('/') ? m[1] : `/${m[1]}`, { noBust: true });
    const bcc = bundle.headers.get('cache-control') || '';
    assert(/immutable/.test(bcc) && /max-age=\d{7,}/.test(bcc), `bundle should be long-lived and immutable, got "${bcc}"`);
  });
  await step('frontend: SPA deep link', async () => {
    const r = await get('/portfolio'); assert(r.status === 200 && (r.headers.get('content-type') || '').includes('text/html'), `HTTP ${r.status}`);
  });
  await releaseStep('frontend: served release matches commit', async () => {
    const r = await get('/version.json'); assert(r.status === 200, `HTTP ${r.status}`);
    const v = await r.json();
    if (EXPECTED_SHA) assert(v.sha === EXPECTED_SHA, `serving ${v.sha}, expected ${EXPECTED_SHA}`);
    assert(v.branch && !Number.isNaN(Date.parse(v.deployedAt || v.builtAt)), `version.json lacks branch/deployedAt: ${JSON.stringify(v)}`);
    assert(v.releaseId === v.sha, `releaseId ${v.releaseId} does not match frontend SHA ${v.sha}`);
    if (EXPECTED_BRANCH) assert(v.branch === EXPECTED_BRANCH, `built from ${v.branch}, expected ${EXPECTED_BRANCH}`);
    frontendRelease = v;
  });
  await releaseStep('frontend: deployed bundles contain the order-type card selector', async () => {
    const html = await (await get('/')).text();
    const first = html.match(/<script[^>]+src="([^"]+\.js)"/);
    assert(first, 'index.html references no script bundle');
    const queue = [first[1].replace(/^\//, '')], seen = new Set(), missing = new Set(UI_MARKERS);
    while (queue.length && seen.size < 200 && missing.size) {
      const f = queue.shift(); if (seen.has(f)) continue; seen.add(f);
      const r = await get(`/${f}`, { noBust: true }); if (r.status !== 200) continue;
      const js = await r.text();
      for (const m of [...missing]) if (js.includes(m)) missing.delete(m);
      for (const c of js.matchAll(/["'`](?:\.\/)?(chunk-[\w-]+\.js)["'`]/g)) queue.push(c[1]);
    }
    assert(!missing.size, `deployed frontend (${seen.size} files scanned) is missing expected UI text: ${[...missing].join(' | ')}`);
  });

  // 2. Backend reachability and PostgreSQL. /actuator is not routed through CloudFront, so ALB target health (which
  // polls /actuator/health, including the data source) is verified by scripts/aws-release.sh. Here we use the public
  // /yall/hello/{username} endpoint, which looks the user up in PostgreSQL (200 only if the row is found).
  await step('backend + database: public user lookup through CloudFront', async () => {
    await retry(async () => {
      const r = await get(`/yall/hello/${encodeURIComponent(USER)}`); assert(r.status === 200, `HTTP ${r.status}`);
    }, { attempts: 24, delayMs: 5000 });
  });

  // 3. Authentication, JWT and an authenticated database read
  let token;
  await step('auth: login issues a JWT', async () => {
    const r = await get('/yall/users/login', { method: 'POST', noBust: true, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: USER, password: PASS }) });
    assert(r.status === 200, `login HTTP ${r.status}`);
    token = (await r.json()).token; assert(token, 'no token in response');
  });
  // 4. WebSocket / STOMP security + connectivity
  await step('websocket: STOMP CONNECT without a token is rejected', async () => {
    const c = openStomp({}); await c.opened;
    const reply = c.next(f => f.command === 'ERROR' || f.command === 'CONNECTED', 10000);
    c.connect();
    const f = await reply; c.ws.close();
    assert(f.command === 'ERROR', 'unauthenticated STOMP session was accepted');
  });

  if (token) {
    const auth = { Authorization: `Bearer ${token}` };
    await releaseStep('release: authenticated backend version matches frontend', async () => {
      const unauthenticated = await get('/yall/version');
      assert(unauthenticated.status === 401 || unauthenticated.status === 403,
        `version endpoint should require authentication, HTTP ${unauthenticated.status}`);
      const r = await get('/yall/version', { headers: auth });
      assert(r.status === 200, `HTTP ${r.status}`);
      const v = await r.json();
      assert(v.sha === frontendRelease?.sha, `backend SHA ${v.sha} differs from frontend SHA ${frontendRelease?.sha}`);
      assert(v.releaseId === frontendRelease?.releaseId, `backend release ${v.releaseId} differs from frontend release ${frontendRelease?.releaseId}`);
      assert(v.deployedAt === frontendRelease?.deployedAt, 'backend and frontend deployment timestamps differ');
      if (EXPECTED_SHA) assert(v.sha === EXPECTED_SHA, `serving ${v.sha}, expected ${EXPECTED_SHA}`);
      assert(!Number.isNaN(Date.parse(v.deployedAt)), `invalid deployedAt: ${v.deployedAt}`);
    });
    await step('dashboard: authenticated account overview loads', async () => {
      const r = await get('/yall/home', { headers: auth });
      assert(r.status === 200, `HTTP ${r.status}`);
    });
    await step('stock details: authenticated quote loads', async () => {
      const r = await get(`/yall/stocks/${encodeURIComponent(SYMBOL)}`, { headers: auth });
      assert(r.status === 200, `HTTP ${r.status}`);
    });
    await step('search: authenticated stock search loads', async () => {
      const r = await get(`/yall/search?q=${encodeURIComponent(SYMBOL)}`, { headers: auth });
      assert(r.status === 200, `HTTP ${r.status}`);
    });
    await step('watchlist: authenticated list loads', async () => {
      const r = await get('/yall/watchlist', { headers: auth });
      assert(r.status === 200, `HTTP ${r.status}`);
    });
    await step('database: authenticated read of the user record', async () => {
      const r = await get('/yall/users/me', { headers: auth }); assert(r.status === 200, `HTTP ${r.status}`);
    });
    await step('auth: protected endpoint rejects a missing token', async () => {
      const r = await get('/yall/users/me'); assert(r.status === 401 || r.status === 403, `HTTP ${r.status}`);
    });

    // 5. Real-time prices. The backend reports whether the market is open; ticks are only required while it is.
    // If the status cannot be read, stay strict and require ticks.
    let market;
    try {
      const r = await get('/yall/market-data/status', { headers: auth });
      if (r.status === 200) market = await r.json();
    } catch { /* unknown market state: stay strict */ }
    const marketClosed = market?.marketOpen === false;

    const quotePrice = async () => {
      const r = await get(`/yall/stocks/${encodeURIComponent(SYMBOL)}`, { headers: auth });
      return r.status === 200 ? (await r.json()).price : undefined;
    };
    const subscribe = async (c) => {
      const receipt = c.next(f => f.command === 'RECEIPT' || f.command === 'ERROR', 10000);
      c.ws.send(frame('SUBSCRIBE', { id: 'smoke-1', destination: `/topic/prices.${SYMBOL}`, ack: 'auto', receipt: 'smoke-sub-1' }));
      const r = await receipt;
      assert(r.command === 'RECEIPT', `SUBSCRIBE rejected: ${r.headers.message}`);
    };

    await releaseStep(`websocket: authenticated STOMP connects and ${SYMBOL} price ticks stream`, async () => {
      if (market?.marketOpen === true) {
        assert(!market.authFailed, 'market is open but the market-data provider rejected authentication (authFailed)');
        assert(!market.budgetReached, 'market is open but the market-data API budget is exhausted (budgetReached)');
      }
      // Ask the server for heartbeats: they prove the socket is alive end to end (CloudFront, ALB, broker) even when the price is flat.
      const c = openStomp({ Authorization: `Bearer ${token}`, 'heart-beat': '0,10000' }); await c.opened;
      const connected = c.next(f => f.command === 'CONNECTED' || f.command === 'ERROR', 10000);
      c.connect();
      const first = await connected; assert(first.command === 'CONNECTED', `STOMP error: ${first.headers.message}`);
      if (marketClosed) {
        try { await subscribe(c); } finally { c.ws.close(); }
        return { skip: 'market closed; STOMP CONNECT and SUBSCRIBE succeeded, tick check not required' };
      }
      const ticks = [];
      let closedEarly = false;
      c.ws.addEventListener('close', () => { closedEarly = true; });
      let heartbeats = 0;
      c.ws.addEventListener('message', ev => { if (/^\s*$/.test(String(ev.data))) heartbeats++; });
      let startPrice;
      try {
        await subscribe(c);
        startPrice = await quotePrice();
        await new Promise(resolve => {
          const timer = setTimeout(resolve, PRICE_TIMEOUT_MS);
          c.listeners.add(f => {
            if (f.command !== 'MESSAGE' || !String(f.headers.destination).startsWith('/topic/prices.')) return;
            let t; try { t = JSON.parse(f.body); } catch { return; }
            if (!Number.isFinite(t.price)) return;
            ticks.push(t); if (ticks.length >= 2) { clearTimeout(timer); resolve(); }
          });
        });
      } finally { c.ws.close(); }
      if (ticks.length >= 2) return;
      // The server only publishes a tick when the price changes. Fewer than two ticks is tolerated only when the stream is
      // proven healthy (subscription receipted, socket open, server heartbeats arriving) AND the quote did not move.
      const endPrice = await quotePrice();
      const flat = startPrice !== undefined && startPrice === endPrice;
      if (flat && !closedEarly && heartbeats > 0) {
        return { skip: `${SYMBOL} price unchanged at ${endPrice} for ${PRICE_TIMEOUT_MS / 1000}s (${ticks.length} tick(s), ${heartbeats} heartbeat(s)); stream healthy, nothing to deliver` };
      }
      throw new Error(`received ${ticks.length} tick(s) in ${PRICE_TIMEOUT_MS / 1000}s, need 2 (connection ${closedEarly ? 'dropped' : 'open'}, ${heartbeats} heartbeat(s), price ${startPrice} -> ${endPrice}, market ${JSON.stringify(market)})`);
    });

    await step('auth: logout revokes the smoke token', async () => {
      const r = await get('/yall/users/logout', { method: 'POST', noBust: true, headers: auth }); assert(r.status < 300, `HTTP ${r.status}`);
    });
  }

  if (failures) { console.error(`${failures} smoke check(s) failed.`); process.exit(1); }
  console.log('All smoke checks passed.');
}

main().catch(e => { console.error(e); process.exit(1); });
