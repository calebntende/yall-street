#!/usr/bin/env node
// Visual regression: local production build vs the deployed site, same viewports/themes/account/backend data.
// The local build (client/app/dist/leap-client/browser) is served from a tiny static server whose API calls
// (/api, /yall) are proxied to SITE_URL, so both sides render identical data and any difference is the frontend release.
// WebSocket is stubbed and animations/dynamic values are frozen or masked for determinism.
// Baselines are never written: every run compares live local-vs-deployed and fails on unexpected differences.
//   Setup:  cd client/app && npm i --no-save playwright && npx playwright install chromium
//   Run:    SITE_URL=https://... VISUAL_USERNAME=... VISUAL_PASSWORD=... node scripts/visual-compare.mjs
// Env: SITE_URL, DIST_DIR, OUT_DIR (default visual-report), VISUAL_THRESHOLD (fraction of differing pixels, default 0.002),
//      VISUAL_ROUTES (comma list, default below). Without credentials only public routes are compared.
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { extname, join, normalize, resolve } from 'node:path';

const require = createRequire(resolve('client/app/package.json'));
const { chromium } = require('playwright');

const SITE_URL = (process.env.SITE_URL || 'https://d2qgn7v42nhsyz.cloudfront.net').replace(/\/$/, '');
const DIST_DIR = resolve(process.env.DIST_DIR || 'client/app/dist/leap-client/browser');
const OUT_DIR = resolve(process.env.OUT_DIR || 'visual-report');
const THRESHOLD = Number(process.env.VISUAL_THRESHOLD || 0.002);
const { VISUAL_USERNAME: USER, VISUAL_PASSWORD: PASS } = process.env;
const PUBLIC_ROUTES = ['/login', '/register'];
const AUTH_ROUTES = ['/dashboard', '/orders', '/orders/history', '/portfolio', '/account', '/settings'];
const routes = (process.env.VISUAL_ROUTES ? process.env.VISUAL_ROUTES.split(',') : [...PUBLIC_ROUTES, ...(USER && PASS ? AUTH_ROUTES : [])]);
const VIEWPORTS = { desktop: { width: 1440, height: 900 }, mobile: { width: 390, height: 844 } };
const THEMES = ['light', 'dark'];
const MIME = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.svg': 'image/svg+xml', '.png': 'image/png', '.ico': 'image/x-icon', '.woff2': 'font/woff2' };

const STUB = `
  window.WebSocket = class { constructor() { setTimeout(() => this.onerror && this.onerror(new Event('error')), 0); } send() {} close() {} addEventListener() {} removeEventListener() {} };
  Date.now = (() => { const t = Date.now(); return () => t; })();
`;
const FREEZE = `*,*::before,*::after{animation:none!important;transition:none!important;caret-color:transparent!important}
  [data-visual-mask],.price,.quote,.ticker,time,[class*="spark"],[class*="chart"],canvas{visibility:hidden!important}`;

function startLocalServer() {
  const server = createServer(async (req, res) => {
    const url = new URL(req.url, 'http://localhost');
    if (/^\/(api|yall|ws)(\/|$)/.test(url.pathname)) {
      const body = await new Promise(ok => { const c = []; req.on('data', d => c.push(d)); req.on('end', () => ok(Buffer.concat(c))); });
      const headers = { ...req.headers }; delete headers.host;
      const up = await fetch(SITE_URL + req.url, { method: req.method, headers, body: ['GET', 'HEAD'].includes(req.method) ? undefined : body });
      res.writeHead(up.status, { 'content-type': up.headers.get('content-type') || 'application/json' });
      return res.end(Buffer.from(await up.arrayBuffer()));
    }
    let file = join(DIST_DIR, normalize(url.pathname));
    if (!file.startsWith(DIST_DIR)) { res.writeHead(403); return res.end(); }
    let data = await readFile(file).catch(() => null);
    if (!data || url.pathname === '/') { file = join(DIST_DIR, 'index.html'); data = await readFile(file); }
    res.writeHead(200, { 'content-type': MIME[extname(file)] || 'application/octet-stream' });
    res.end(data);
  });
  return new Promise(ok => server.listen(0, '127.0.0.1', () => ok({ server, url: `http://127.0.0.1:${server.address().port}` })));
}

async function login(origin) {
  const res = await fetch(`${SITE_URL}/yall/users/login`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ username: USER, password: PASS }) });
  if (!res.ok) throw new Error(`Visual-test login failed with HTTP ${res.status}`);
  return res.json();
}

async function capture(browser, origin, route, vp, theme, auth) {
  const ctx = await browser.newContext({ viewport: VIEWPORTS[vp], colorScheme: theme, reducedMotion: 'reduce', serviceWorkers: 'block' });
  await ctx.addInitScript(STUB);
  await ctx.addInitScript(([t, a]) => {
    localStorage.setItem('yallst.appearance', t);
    if (a) { sessionStorage.setItem('token', a.token); sessionStorage.setItem('user', JSON.stringify(a.user)); }
  }, [theme, auth]);
  const page = await ctx.newPage();
  await page.goto(origin + route, { waitUntil: 'networkidle', timeout: 45000 }).catch(() => undefined);
  await page.addStyleTag({ content: FREEZE });
  await page.waitForTimeout(500);
  const png = await page.screenshot({ fullPage: true });
  const finalPath = new URL(page.url()).pathname;
  await ctx.close();
  return { png, finalPath };
}

// Pixel diff inside the browser (canvas) so no image library is required.
async function diff(page, a, b) {
  return page.evaluate(async ([x, y]) => {
    const load = src => new Promise(ok => { const i = new Image(); i.onload = () => ok(i); i.src = 'data:image/png;base64,' + src; });
    const [ia, ib] = await Promise.all([load(x), load(y)]);
    const w = Math.max(ia.width, ib.width), h = Math.max(ia.height, ib.height);
    const px = img => { const c = document.createElement('canvas'); c.width = w; c.height = h; const g = c.getContext('2d'); g.drawImage(img, 0, 0); return g.getImageData(0, 0, w, h); };
    const da = px(ia), db = px(ib);
    const out = document.createElement('canvas'); out.width = w; out.height = h;
    const og = out.getContext('2d'), od = og.createImageData(w, h);
    let bad = 0;
    for (let i = 0; i < da.data.length; i += 4) {
      const d = Math.abs(da.data[i] - db.data[i]) + Math.abs(da.data[i + 1] - db.data[i + 1]) + Math.abs(da.data[i + 2] - db.data[i + 2]) + Math.abs(da.data[i + 3] - db.data[i + 3]);
      if (d > 48) { bad++; od.data.set([255, 0, 0, 255], i); } else { od.data.set([da.data[i], da.data[i + 1], da.data[i + 2], 40], i); }
    }
    og.putImageData(od, 0, 0);
    return { ratio: bad / (w * h), sizeA: [ia.width, ia.height], sizeB: [ib.width, ib.height], diffPng: out.toDataURL('image/png').split(',')[1] };
  }, [a.toString('base64'), b.toString('base64')]);
}

const { server, url: localUrl } = await startLocalServer();
const browser = await chromium.launch();
const auth = USER && PASS ? await login() : null;
await mkdir(OUT_DIR, { recursive: true });
const helper = await (await browser.newContext()).newPage();
const results = [];
for (const route of routes) for (const vp of Object.keys(VIEWPORTS)) for (const theme of THEMES) {
  const name = `${route.replace(/\W+/g, '_').replace(/^_/, '') || 'root'}-${vp}-${theme}`;
  const needsAuth = AUTH_ROUTES.includes(route);
  const [local, remote] = await Promise.all([
    capture(browser, localUrl, route, vp, theme, needsAuth ? auth : null),
    capture(browser, SITE_URL, route, vp, theme, needsAuth ? auth : null),
  ]);
  const d = await diff(helper, local.png, remote.png);
  await writeFile(join(OUT_DIR, `${name}.local.png`), local.png);
  await writeFile(join(OUT_DIR, `${name}.deployed.png`), remote.png);
  await writeFile(join(OUT_DIR, `${name}.diff.png`), Buffer.from(d.diffPng, 'base64'));
  const ok = d.ratio <= THRESHOLD && local.finalPath === remote.finalPath;
  results.push({ name, ok, ratio: d.ratio, localSize: d.sizeA, deployedSize: d.sizeB, localPath: local.finalPath, deployedPath: remote.finalPath });
  console.log(`${ok ? 'PASS' : 'FAIL'} ${name} diff=${(d.ratio * 100).toFixed(3)}% local=${d.sizeA.join('x')} deployed=${d.sizeB.join('x')}`);
}
await browser.close(); server.close();

const rows = results.map(r => `<tr class="${r.ok ? 'ok' : 'bad'}"><td>${r.name}</td><td>${(r.ratio * 100).toFixed(3)}%</td><td>${r.localSize.join('x')} / ${r.deployedSize.join('x')}</td>`
  + `<td><a href="${r.name}.local.png">local</a> <a href="${r.name}.deployed.png">deployed</a> <a href="${r.name}.diff.png">diff</a></td></tr>`).join('\n');
await writeFile(join(OUT_DIR, 'report.html'), `<!doctype html><meta charset=utf-8><title>Visual comparison</title><style>.bad{background:#fdd}.ok{background:#dfd}td{padding:4px 10px}</style>`
  + `<h1>Local build vs ${SITE_URL}</h1><p>Threshold ${(THRESHOLD * 100).toFixed(2)}% differing pixels. Authenticated routes: ${auth ? 'included' : 'skipped (no credentials)'}.</p><table>${rows}</table>`);
await writeFile(join(OUT_DIR, 'report.json'), JSON.stringify({ siteUrl: SITE_URL, threshold: THRESHOLD, results }, null, 2));
const failed = results.filter(r => !r.ok);
console.log(`${results.length - failed.length}/${results.length} comparisons within threshold. Report: ${join(OUT_DIR, 'report.html')}`);
process.exit(failed.length ? 1 : 0);
