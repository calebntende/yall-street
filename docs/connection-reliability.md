# Connection reliability and fault tolerance

How realtime (STOMP over WebSocket) connections recover, what was found when auditing disconnects, and how to
diagnose and reproduce failures on the Linux dev VM.

## Findings (root causes)

| # | Area | Finding | Evidence |
|---|------|---------|----------|
| 1 | Dev VM resources | 7.8 GiB RAM, **no swap**, ~0.8 GiB available while Kafka (1 GiB heap), SonarQube (+Elasticsearch), RabbitMQ, Jenkins, `ng serve`, the API, Maven and the VS Code server all run. | `scripts/dev-diagnostics.sh`; `free -m` |
| 2 | VM stability | Repeated reboots; one boot ended with no shutdown record 15 minutes before the next boot (hard stop/freeze). No kernel OOM-kill lines were found, so the cause is host-level or a memory-pressure stall, not a logged OOM. Containers show `restarts=0`, `oomKilled=false`. | `last -x reboot`, `journalctl --list-boots` |
| 3 | SSH | Memory pressure stalls `sshd` and the VS Code server, which looks like an SSH drop and kills any foreground `npm start` / `run-local.sh` started from the VS Code terminal. | tmux section below |
| 4 | Browser heartbeats | stompjs used `setInterval` for outgoing heartbeats. Browsers throttle timers in background tabs (about 1/min), so heartbeats were missed and the 10 s/10 s contract closed the socket after about 20 s. | stompjs 7.5 `heartbeatStrategy` |
| 5 | JWT expiry | Tokens last 60 minutes and the server closes the socket (code 1008, "Token expired") at expiry. The client then retried with the stored token. There is no refresh endpoint, so sign-in is required. | `StompSessionExpiry`, `application.yml` |
| 6 | Reconnect logic | An ERROR frame followed by the socket close counted as two outages, doubling the backoff step. There was no connection timeout, no guard against callbacks from a superseded client, and no wake-up resync after a hidden tab. | `realtime.service.ts` |
| 7 | Backend observability | Disconnect logs had no session id, close code, reason or duration. The subscription counter only decremented on explicit UNSUBSCRIBE, so it drifted upward as sockets dropped. Repeated disconnect events were double counted. | `WebSocketMetrics` |
| 8 | RabbitMQ | Not a cause. STOMP negotiation verified live: `heart-beat:10000,10000`. The relay system session uses 10 s/10 s. | raw STOMP CONNECT to `:61613` |
| 9 | Angular proxy / navigation | Not a cause. `/ws` proxies with `ws: true`. `RealtimeService` is a root singleton; page changes only release ref-counted topic subscriptions, never the socket. Only `AuthService.clear()` (logout) disconnects. | `proxy.conf.json`, grep of `disconnect()` callers |
| 10 | Retry schedule | The retry cap was incremented before exponentiation, making the first cap 2 s instead of 1 s. The cap sequence is now 1, 2, 4, 8, 16, then 30 s; half-jitter remains to avoid synchronized retries. | `realtime.service.ts` |
| 11 | Admin alert recovery | Admin reconnects refreshed the snapshot but could leave a different alert list displayed if the open-alert count stayed the same. The list is now always refetched after reconnect. | `admin-dashboard.ts` |

## Status visibility and current environment evidence

- The displayed reconnect state follows STOMP lifecycle callbacks: `live` is set only by STOMP `onConnect`, and a WebSocket close or STOMP error marks the connection as reconnecting. It therefore indicates a real loss of the STOMP session, even though authenticated REST polling may continue; it is not itself proof that every API request has failed.
- The administrator status labels are presentation only. The shared top bar and admin overview hide them for administrators except the authenticated `priya` login; this does not change the realtime service, permissions, background refreshes, or `WebSocketMetrics`. The admin overview keeps its “Read-only access” badge.
- The last accepted realtime message timestamp is retained during an outage and included with the stale-data notice. Existing account, orders, portfolio, notification and watchlist views keep their last successful response and resynchronize from REST after reconnect.
- A public CloudFront probe on 2026-12-16 returned HTTP 200 for `/`, and a valid HTTP/1.1 WebSocket upgrade to `/ws` returned 101. This confirms the public edge currently forwards the WebSocket upgrade; it does not verify STOMP authentication or subscriptions. `/version.json` returned 403, which is an AWS release-metadata/origin issue distinct from the WebSocket path and should be checked in the configured deployment. CloudFront, ALB and ECS settings are not managed as code in this repository.
- Neither localhost service was running during this inspection. AWS application logs and browser console logs were not available, so environment-specific disconnect causes cannot be attributed from runtime logs here.

Library versions checked first: `@stomp/stompjs` 7.5.0 (supports `heartbeatStrategy`, `connectionTimeout`),
Spring Boot 3.5.16 (`BrokerAvailabilityEvent`, relay heartbeat setters), RabbitMQ 3.13.7 STOMP plugin.

## Frontend behaviour

`RealtimeService` is a root singleton: one STOMP client per browser tab (`sessionStorage` is per tab).

- Heartbeats 10 s in / 10 s out; `TickerStrategy.Worker` (falls back to `setInterval` where `Worker` is missing).
- `connectionTimeout` 10 s so a half-open attempt cannot hang.
- Reconnect delay `min(30 s, 1 s * 2^attempt)` with half jitter (`[cap/2, cap]`), one stompjs timer, never overlapping.
- `beforeConnect` re-reads the JWT on every attempt. An expired token is never sent: the client stops and the state is `offline` until the user signs in again.
- An authentication ERROR frame stops reconnecting. Explicit logout (`disconnect()`) stops the client and ignores late events from it.
- After every reconnect, topic and user-queue subscriptions are restored once (stale handles are discarded first) and `reconnected$` fires. Consumers refetch through existing REST endpoints: account/balances, holdings, orders, notifications, market indices, admin metrics, and the watchlist.
- A tab that was hidden for 30 s or more emits `reconnected$` when it becomes visible again.
- The last known data stays on screen. The top bar shows "Reconnecting…" only after an outage lasts 3 s, and "Data may be out of date" once offline.
- The stale-data notice retains and displays the time of the last accepted realtime update.
- Orders are never queued or replayed: `placeOrder` throws while not live, and `clientOrderId` is generated per user action.

## Backend behaviour

- Heartbeat 10 s both ways for the in-memory broker and the RabbitMQ relay (dead link noticed in about 20 s).
- `WebSocketMetrics` logs `STOMP connected|disconnected sessionId=… closeCode=… closeReason=… durationMs=… connections=… brokerAvailable=…`, and `STOMP broker relay unavailable|available again`. Close reasons are only logged for server-issued values (`Token_expired`); anything else is `other`. JWTs, credentials, user names and payloads are never logged.
- Disconnect handling is idempotent per session id, and state is bounded by live sessions (no queues, pools or retries added).
- Spring's relay reconnects its system session to RabbitMQ by itself (fixed 5 s interval). Browser sessions receive an ERROR frame during the outage and reconnect with backoff.

## Diagnostics

```bash
bash scripts/dev-diagnostics.sh                      # memory, OOM kills, reboots, containers, ports
bash scripts/dev-diagnostics.sh .dev-logs/run-local.log   # also the recent STOMP events
```

Reading the output:

- **OOM kills**: `Kernel OOM kills` lines, `oomKilled=true`, or `Killed` in the tmux log. Also `journalctl -k | grep -i oom`.
- **Container restarts**: `restarts=` greater than 0 or a recent `startedAt`. Compose now sets `restart: unless-stopped` on PostgreSQL, Kafka and RabbitMQ, so they return after a reboot.
- **VM reboots**: many `reboot` rows in `last -x`; a boot with no matching `shutdown` row before the next one means a hard stop. Check the provider console or instance status checks.
- **SSH interruptions**: if `MemAvailable` is below roughly 1 GiB with no swap, suspect memory pressure first. Client-side, add to `~/.ssh/config`: `ServerAliveInterval 30` and `ServerAliveCountMax 6`. Server-side (needs root, not changed here): `ClientAliveInterval 60`, `ClientAliveCountMax 5`.
- **Resource contention**: stop what you do not need, for example `docker stop sonarqube` when not running analysis, and avoid running Jenkins builds on the dev VM while developing. Kafka's heap is capped at 512 MiB in Compose (override with `KAFKA_HEAP_OPTS`). Adding swap or RAM is the durable fix.

## Persistent dev session with tmux

A foreground terminal dies with the SSH/VS Code connection; tmux keeps the app running.

```bash
sudo dnf install -y tmux            # once (Amazon Linux); apt-get on Debian/Ubuntu
bash scripts/dev-tmux.sh            # starts run-local.sh (Java 21 selected by the script) in session "yall-dev"
bash scripts/dev-tmux.sh attach     # reattach after reconnecting; detach with Ctrl-b d
bash scripts/dev-tmux.sh status
bash scripts/dev-tmux.sh stop
```

Output is also appended to `.dev-logs/run-local.log` (git-ignored). Pass `--with-insights` after the action to forward
it to `run-local.sh`, for example `bash scripts/dev-tmux.sh start --with-insights`.

## Reproducing and validating recovery

Sign in at http://127.0.0.1:4200 and open the dashboard. Watch the top bar and the browser Network → WS tab.

| Scenario | How | Expected |
|----------|-----|----------|
| Network interruption | DevTools → Network → Offline for 10 s, then back online | After about 3 s "Reconnecting…"; on return it disappears, data refreshes over REST, one `/ws` socket. |
| Backgrounded tab | Switch tabs for over a minute | Socket stays up (worker heartbeats); on return data refetches once. |
| RabbitMQ restart | `docker restart team-9---leap-run-3-rabbitmq-1` | API logs `broker relay unavailable` then `available again`; browser reconnects with backoff of 30 s at most. |
| Spring Boot restart | Stop and restart the API | Reconnecting indicator, then live again with subscriptions restored once. |
| Expired JWT | Wait 60 min, or set `app.jwt.expiration-minutes` low | Server logs `Closing STOMP session … token-expired` and `closeCode=1008`; the client goes offline and does not retry with the old token. Sign in again. |
| Logout | Sign out | Socket closes once, no reconnect attempts. |
| Frontend tests | `cd client/app && CI=true ng test --no-watch` (Node 22.22+) | All pass. |
| Backend tests | `cd server && mvn test` (Java 21) | All pass. |

## Remaining limitations

- No JWT refresh endpoint exists; an expired session needs a new sign-in.
- The VM has no swap and shares memory with SonarQube, Jenkins and Kafka. Reboots with no logged cause need provider-level investigation.
- `sshd` keepalive and swap need root and were not changed.
- Spring's relay reconnect interval to RabbitMQ is fixed (5 s) and not configurable in Spring 6.2.
- Orders sent in the instant before a drop are not retried by design; check order history after reconnecting.

## Animation stall after ~1 minute (root cause and fix)

**Root cause.** `ClientDashboard` (1 s `/yall/home` poll), `ClientPortfolio` and `StockDetails` bumped `priceFlashResetVersion` on every REST poll. That value drives `[priceFlashReset]` (`PriceFlashDirective`) and `[resetAnimation]` (`RollingPrice`), which re-baseline and cancel any running flash and suppress the digit roll. Any price change delivered by a poll was therefore never animated, and a running flash was cancelled. Animations only appeared when a WebSocket tick landed between polls, so they seemed to work at first and then stop as tick/poll phase drifted. A hung poll request (no timeout) could also stop the self-scheduling poll, freezing the account-value odometer; one error forced a fixed 30 s gap.

**Fix.** Reset only on first load or after a WebSocket reconnect (`rebaseOnNextLoad`, reconnect baseline symbols). The dashboard poll now has a 10 s timeout and exponential retry backoff (max 30 s). `[realtime]`/`[dashboard]` console diagnostics log connects, connection loss and refresh failures. The daily API cap, poll cadence and WebSocket backoff are unchanged.

**Files.** `dashboards/client-dashboard.ts`, `dashboards/client-portfolio.ts`, `stocks/stock-details.ts`, `shared/realtime.service.ts`, `dashboards/client-dashboard.spec.ts`.

**Verification.** `ng test`: 237/237 pass on a clean worktree. Not done: 15-minute live local and AWS runs with forced disconnects (local API cannot boot due to duplicate Flyway V21 migrations on this branch; no AWS URL/credentials). The headless probe approach is a STOMP client logging ticks versus REST total-value changes.
