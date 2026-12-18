# Fullstack Stock Trading

## Team
- Caleb Ntende
- Aakrista Thapa
- Amaneet Sidhu
- Han Vo
- Saiesh Kesireddy

Git strategy: Trunk-Based Development

## Project structure
- `client/app/`: Angular login, registration, dashboard, stock details, portfolio, and order screens.
- `server/`: Spring Boot API, services, repositories, and PostgreSQL persistence.
- `server/src/main/resources/db/migration/`: versioned Flyway schema migrations.
- `server/src/main/resources/db/dev/`: demo data loaded only with the `dev` profile.
- `api-contract/trading-api.yaml`: API request and response contract.
- `docs/`: design documentation.
- `docs/analyst-metric-definitions.md`: proposed metric definitions and data caveats for BR-16/17.
- `docker-compose.yml`: local PostgreSQL service.
- `docs/connection-reliability.md`: STOMP/WebSocket resilience, dev-VM diagnostics and tmux workflow.
- `scripts/dev-diagnostics.sh`, `scripts/dev-tmux.sh`: read-only host diagnostics and a persistent tmux dev session.

## Database design

The browser communicates with the Spring Boot API; only the backend connects to PostgreSQL.
Flyway applies versioned schema migrations and Hibernate validates entity mappings.
PostgreSQL stores user accounts, cash balances, portfolio positions, watchlists, latest
market quotes, company names and exchanges, executed trades, and dated account-value snapshots.

Closed-market orders are stored as pending and processed when the exchange session reopens.
Placement checks available cash or shares after accounting for other pending orders; cash or
shares are held until execution or cancellation. Execution rechecks availability and fills at
the quote when the order executes. Limit buys wait for a quote at or below the limit; limit sells
wait for a quote at or above it, and execute at the current quote or better. Pending orders can
be cancelled from order history, releasing their hold. Fauxnance
cache-first quotes are used when `MARKET_DATA_API_KEY` is configured; quote batches refresh
at the configured interval and the last usable quote remains cached locally. Without a key,
seeded quotes and the demo simulator remain active. Fauxnance data is delayed and may be stale;
it is educational data, not for investment use. Stock chart history and fundamentals still
use the existing simulated/unavailable-provider fallback.

## CI/CD (GitHub Actions)

- **Pull requests to `main`** run [`ci.yml`](.github/workflows/ci.yml): Angular tests + build, Spring Boot tests + jar,
  embedded-Kafka integration tests. Nothing is deployed from a PR.
- Database migrations deploy automatically too: they are linted (expand-and-contract), tested on a throwaway PostgreSQL against the deployed schema, snapshotted (RDS) and run as a serialized ECS task before the new backend starts; see [docs/github-actions-cd.md](docs/github-actions-cd.md#deployment-lifecycle-every-merge-to-main).
- **Merging to `main`** (or a manual *Run workflow* on `main`) runs [`deploy.yml`](.github/workflows/deploy.yml): the same
  validation on the merge commit, then the Angular UI (S3 + CloudFront) and the Spring Boot API (ECR + ECS) are both built
  from that SHA, deployed, smoke-tested (frontend, health/DB, JWT login, dashboard, stock detail/search/watchlist,
  matching authenticated release metadata, WebSocket/STOMP, live price ticks) and
  automatically rolled back if anything fails. Releases are serialized and stale commits never overwrite newer ones.
  The live commit is shown at `<site>/version.json`, authenticated `/yall/version`, and as the image tag / `APP_VERSION`
  of the ECS task. Release ID and deployment timestamp are shared by both components.
- AWS access uses GitHub OIDC (no stored keys). **One-time manual setup** (OIDC provider, IAM role, `production`
  environment with `AWS_DEPLOY_ROLE_ARN`, `SMOKE_USERNAME`/`SMOKE_PASSWORD`, branch protection), verification steps and
  troubleshooting are in [docs/github-actions-cd.md](docs/github-actions-cd.md). The database is never reset or deleted.

The [`Jenkinsfile`](Jenkinsfile) and `ci/scripts/` are a separate optional CI pipeline, not the AWS deployment authority.
Do not enable it as a second automatic deployer; GitHub Actions is the single source of truth for AWS. See
[docs/jenkins-ci-cd.md](docs/jenkins-ci-cd.md) and [docs/github-actions-cd.md](docs/github-actions-cd.md).

## Deploy to AWS manually (break-glass)

[`scripts/deploy-aws-backend.sh`](scripts/deploy-aws-backend.sh) builds the jar and UI from the current (committed)
HEAD and runs the same [`scripts/aws-release.sh`](scripts/aws-release.sh) as the workflow. It needs the AWS CLI with
credentials for the account, Docker, jq, Maven, Java 21, Node 22+ and `SMOKE_USERNAME`/`SMOKE_PASSWORD`. Defaults
(`us-east-1`, account `003089284842`, ECR `yall-street-api`, cluster `yall-street`, service `api`, the UI bucket and
CloudFront distribution) can be overridden with environment variables listed in the script header.

## Run locally

Prerequisites: Java 21, Maven, npm, and PostgreSQL. The launcher supports the Docker Compose
plugin or standalone `docker-compose`; if neither is available, it uses an existing local
PostgreSQL service. Angular 22 needs Node 22.22.3 or newer on supported release lines. If the
system Node is older, the script downloads Node 22.22.3 into the npm cache and uses it for the
frontend without changing project dependencies.

### Set your Fauxnance API key (required)

Stock prices come from the Fauxnance API, so every developer needs their own key. From the
repository root, create your git-ignored `.env` file and put the key in it:

```bash
cp .env.example .env
```

Then edit `.env` and set the key on the `FAUXNANCE_API_KEY=` line:

```text
FAUXNANCE_API_KEY=your-key-here
```

Never commit `.env`. The Spring server reads it directly, `run-local.sh` loads it, and Docker
Compose passes it to the API container.

- `bash ./run-local.sh` stops with `FAUXNANCE_API_KEY is not set. Copy .env.example to .env and
  add your own Fauxnance API key.` if the key is missing.
- `docker compose --profile app up --build` (after `mvn package` in `server/`) starts the API in
  a container. Without a key it stops with `FAUXNANCE_API_KEY is not set. A Fauxnance API key is
  required for stock prices`.

### Start everything with Bash

From the repository root, run:

```bash
bash ./run-local.sh
```

The script starts PostgreSQL when Docker Compose and its daemon are available. Otherwise, it
checks the local database port (5432 by default; set `LOCAL_DB_PORT` to override it, or it will
also detect a ready service on 5433). If `.env` sets `DB_URL`, make sure its port matches the
local PostgreSQL port; `.env.example` uses 5433 for Docker Compose. Kafka is enabled by default:
with Docker Compose the script
starts the local broker and waits for it; without Compose it requires a broker already listening
on port 9092. Set `APP_KAFKA_ENABLED=false` in `.env` if no local Kafka broker is running. It
also starts RabbitMQ with its STOMP plugin and enables the Spring relay by default. Without
Docker Compose, a RabbitMQ STOMP broker must already be listening at `WS_RELAY_HOST:WS_RELAY_PORT`
(defaults to `localhost:61613`). Set `WS_RELAY_ENABLED=false` in `.env` to use Spring's in-memory
STOMP broker instead. The script selects an installed Java 21 runtime for the API; set
`JAVA_21_HOME` if Java 21 is
installed in a non-standard location. Then it starts the API with the `dev` profile and launches
Angular.
Already-running Y'all Street API and frontend services on ports 8083 and 4200 are reused;
other services occupying those ports are left untouched and cause startup to stop with an error.
If the API is reused, the script cannot change its existing relay configuration.
Press Ctrl+C to stop only services started by the script; PostgreSQL, Kafka, and RabbitMQ are left
running. Set `APP_KAFKA_ENABLED=false` to disable Kafka. Open
http://127.0.0.1:4200/login.

To include the optional Python Insights service, create its environment and install its
dependencies once:

```bash
cd insights
python3 -m venv .venv
.venv/bin/python -m pip install -r requirements.txt
cd ..
bash ./run-local.sh --with-insights
```

On Windows, run the script from Git Bash. Install JDK 21, Maven, Node.js, and Python 3 first
(the script also detects JDK 21 under `C:\Program Files\Java`, `Eclipse Adoptium`, `Microsoft`,
`Amazon Corretto`, and `Zulu`; otherwise set `JAVA_21_HOME`). Docker Desktop is optional; on
Windows without Docker Compose, Kafka and the RabbitMQ relay default to off (set
`APP_KAFKA_ENABLED=true` / `WS_RELAY_ENABLED=true` in `.env` to use local brokers). The
virtual environment uses `Scripts` instead of `bin`, and needs Python 3.10–3.13 (Python 3.14 fails
building `pydantic-core`); use `py -3.13` if several versions are installed. To recreate a failed
environment:

```bash
cd insights
rm -rf .venv
py -3.13 -m venv .venv
.venv/Scripts/python.exe -m pip install -r requirements.txt
cd ..
bash ./run-local.sh --with-insights
```

When PostgreSQL runs locally without Docker, the script rewrites the port in `DB_URL` to the one
it detected (for example 5432 instead of `.env.example`'s 5433).

The `--with-insights` option enables Python for that launch; alternatively, set
`PYTHON_INTELLIGENCE_ENABLED=true` in `.env` and run `bash ./run-local.sh`. The script still
requires the usual Java, Node.js, database, and Fauxnance configuration. Use
`APP_KAFKA_ENABLED=false` if Kafka is not available. If Python cannot start, the script continues
with Java Insights.

To choose a different local PostgreSQL port, for example:

```bash
LOCAL_DB_PORT=5433 bash ./run-local.sh
```

### Start services manually

Run each service in its own terminal, starting from the repository root. Start PostgreSQL:

```sh
docker compose up -d postgres
```

### Bash

In a second terminal, start the API with development demo data. It listens on port 8083,
which matches the Angular development proxy:

```bash
export SPRING_PROFILES_ACTIVE=dev
cd server
mvn spring-boot:run
```

In a third terminal, start the Angular app:

```bash
cd client/app
npm install
npm start -- --host 127.0.0.1
```

### PowerShell

In a second terminal, start the API with development demo data:

```powershell
$env:SPRING_PROFILES_ACTIVE = "dev"
Set-Location server
mvn spring-boot:run
```

In a third terminal, start the Angular app:

```powershell
Set-Location client\app
npm install
npm start -- --host 127.0.0.1
```

Open http://127.0.0.1:4200. Register at `/register` or sign in at `/login`.
Demo accounts `alice` and `bob` use password `password123`. Demo credentials are for local
development only. Public registration always creates a `CLIENT` account; staff roles cannot
be selected on the registration form.
The development-only admin account is `admin` with password `password123`. Administrators can
search clients by username, view their read-only, paginated order history, and look up a
specific order by order number at `/admin`.

The PostgreSQL Compose service uses port 5433 and keeps data in a named volume. The `24/7`
branch stores its development data in the isolated `leap_247` schema within that database,
so its Flyway migrations do not conflict with other branches. Its local default connection is
`jdbc:postgresql://localhost:5433/leap_trading?currentSchema=leap_247`.
Every Spring Boot instance must use the same `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, and `JWT_SECRET`.
`docker compose --profile app up --scale server=2` starts replicas that all connect to the Compose
`postgres` service (host ports 8083-8093). Flyway locks the schema history, so concurrent startup is safe.
Override `DB_URL`, `DB_USERNAME`, and `DB_PASSWORD` for another database. Set `JWT_SECRET`
to a secret of at least 32 characters outside local development.

## Optional Python Insights service

The Python service is disabled by default and is not required for Java, Angular, or trading.
When enabled, Spring Boot may use its local deterministic intent classifier for queries the
existing Java classifier does not recognize; Java continues to retrieve portfolio data and
perform financial calculations. If Python is unavailable, the request falls back to the Java
assistant. Calls have a configurable timeout and are not retried.

The local training VM used during setup was Amazon Linux 2023 x86_64 with Python 3.9.23,
7.6 GiB total memory (about 3.2 GiB available), and 38 GiB free disk space. The initial service
uses only small CPU-compatible dependencies; it does not install PyTorch, spaCy models, or
other large machine-learning packages.

On Linux/macOS, install and run it independently:

```bash
cd insights
python3 -m venv .venv
source .venv/bin/activate
python -m pip install -r requirements.txt
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

In PowerShell:

```powershell
Set-Location insights
py -3.12 -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install -r requirements.txt
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

The service provides `GET /health`, `GET /ready`, and
`POST /api/v1/intelligence/classify-intent`. Configure the server with
`PYTHON_INTELLIGENCE_ENABLED=true`, `PYTHON_INTELLIGENCE_URL` (default
`http://localhost:8000`), and `PYTHON_INTELLIGENCE_TIMEOUT_SECONDS` (default `5`).
`run-local.sh` starts and cleans up Python only when the feature flag is explicitly enabled;
the Python process must already have its dependencies installed in `insights/.venv` or
available to `python3`. Use `bash ./run-local.sh --with-insights` to opt in for a single launch,
or set the feature flag in `.env`. Install test-only dependencies with
`python -m pip install -r requirements-dev.txt`. Docker is optional:
`docker compose --profile insights up -d insights`
starts only the service. In Compose, enable Spring integration with
`PYTHON_INTELLIGENCE_ENABLED=true`; its default service URL is `http://insights:8000`. If the
optional service cannot start, `run-local.sh` continues in Java-only mode rather than blocking
the application startup.

## Market data (Fauxnance)

Stock quotes, history and search data come from the Fauxnance API
(`https://api.fauxnance.neueda.com/v1`, contract in `api-contract/fauxnance-openapi.yaml`).
Fundamentals shown on stock details (market cap, P/E, volume and dividends) are fetched server-side
from Yahoo Finance. The Spring server is the only caller; the Fauxnance key never reaches the
browser. Data is delayed and end-of-day or best-effort, not real time.

Environment variables (see `.env.example`; `run-local.sh` loads a git-ignored `.env`):

| Variable | Default | Purpose |
| --- | --- | --- |
| `FAUXNANCE_API_KEY` | none | `X-Api-Key` value. Without it the app serves the last stored prices. |
| `FAUXNANCE_BASE_URL` | `https://api.fauxnance.neueda.com/v1` | API base URL. |
| `FAUXNANCE_DAILY_CAP` | `1000` | Hard stop for calls per America/New_York day (the key's own quota is 2000; AWS sets `1900`, leaving 100 calls headroom). |
| `FAUXNANCE_POLL_SECONDS` | `30` | Seconds between quote polls. |

Rate and budget behaviour:

- Every call goes through one gate (`ApiBudget`). A persisted counter (table `fauxnance_api_usage`,
  keyed by the ET date) survives restarts. Once a day it is raised to the server's `usedToday`
  from `GET /usage`, which costs one call.
- Quote polling runs only Mon-Fri 9:30-16:00 ET, excluding NYSE holidays, as one
  `GET /quotes?symbols=` batch of at most 25 symbols per cycle, about 780 calls a day at 30 s.
  Symbols users have looked at in the last two minutes go first, then the stalest quotes.
- Calls that are not polling (a symbol's daily candles, checking a symbol picked in search, filling
  quotes that were never loaded at startup) may happen outside market hours but count against the
  same cap. Daily candles are fetched once per symbol per ET day and shared by every chart range.
- At the cap, calls stop and the UI shows a "budget reached" banner until the next ET day.
  A 429 pauses calls for a minute. A 401/403 stops calls for the rest of the day. On any failure the
  last stored prices are kept.
- Between polls the server emits a smoothed price every second (a moving average of recent real
  prices that eases toward the latest one). These ticks are marked `FAUXNANCE_SYNTHETIC`, cost
  nothing, and stop when the market closes, when prices freeze at the last real quote.
  Orders always fill at the last real price (`market_quotes.real_price`), never at a smoothed tick.
- Search keeps no per-keystroke cost: the symbol list (`GET /yall/stocks`) is loaded once, cached
  in the browser for 24 hours, and filtered locally with a 200 ms debounce. Picking a ticker that is
  not in the list asks the server to verify it with `GET /symbols/{symbol}` (cached 24 hours).

Limits of Fauxnance: it has no symbol-list or search endpoint and no intraday candles. The 1D chart
is built from this session's ticks, and daily candles flagged `synthetic` by Fauxnance are plotted
as returned. Yahoo Finance fundamentals are cached for the market day; fields Yahoo does not
provide or cannot retrieve remain unavailable.

Tests: `cd server && mvn test` (JUnit with a local HTTP server), `cd client/app && npm test`
(Vitest), and `cd insights && python -m pytest` after installing `requirements-dev.txt` (Python
service). No linter is configured in this project.

## Live prices and trading (STOMP over WebSocket)

The browser opens one connection to `/ws` and authenticates the STOMP `CONNECT` frame with
`Authorization: Bearer <jwt>` (the HTTP handshake itself is open because browsers cannot add headers).
Every `SUBSCRIBE` and `SEND` is checked by `StompSecurityInterceptor`.

| Direction | Destination | Payload |
|---|---|---|
| Server to client | `/topic/prices.{SYMBOL}` | `{symbol, price, bid, ask, volume, seq, ts}`; `bid`, `ask`, `volume` are `null` (not provided by the data source). At most one message per symbol per 200 ms; unchanged prices are not sent. `seq` is per symbol and restarts when the server restarts. |
| Server to client | `/user/queue/orders` | `{clientOrderId, orderId, status, side, symbol, quantity, unitPrice, totalAmount, executedAt, orderType, limitPrice}` |
| Server to client | `/user/queue/positions` | `{symbol, side, ts}`: direct STOMP fallback used when Kafka is disabled |
| Server to client | `/user/queue/portfolio` | `{eventId, accountId, generatedAt, account, positions}`: committed account snapshot and full holdings; clients refresh their existing REST-backed views and chart history |
| Server to client | `/user/queue/insights` | `{eventId, message, generatedAt}`: deterministic, trade-specific message appended to the existing Insights conversation |
| Server to client | `/user/queue/errors` | `{code, message, clientOrderId}` |
| Client to server | `/app/orders.place` | `{clientOrderId, side: BUY or SELL, symbol, quantity, orderType?, limitPrice?}`; omit order type for market orders, and provide limitPrice for limit orders. The same `clientOrderId` replays the original result. Max 10 commands per 10 s per user. |
| Client to server | `/app/orders.cancel` | Not supported; cancel pending orders with `POST /yall/orders/{orderId}/cancel` from order history. |
| Client to server | `/app/orders.amend` | Answered with a `NOT_SUPPORTED` error; cancel a pending order and place a new one to change it. |
| Client to server | `/app/prices.subscribe`, `/app/prices.unsubscribe` | Accepted and ignored; prices are published for every tracked symbol. |

Configuration (`application.yml`): `app.websocket.allowed-origins` (`WS_ALLOWED_ORIGINS`), and
`app.websocket.relay.*` (`WS_RELAY_ENABLED=true` plus host, port, virtual host, login, passcode) to use an external STOMP broker
instead of the in-memory one (heartbeats are 10 s each way; `docker compose --profile relay up rabbitmq` starts a local
RabbitMQ with the STOMP plugin on port 61613). The local Compose broker defaults to the development-only
`leap_local` / `local-only-change-me` credentials; override `WS_RELAY_LOGIN` and `WS_RELAY_PASSCODE` together
if needed. `WS_RELAY_VIRTUAL_HOST` defaults to RabbitMQ's `/` vhost. Nested `/topic/.../...` destinations are
forwarded with dot-separated RabbitMQ routing keys while preserving the client-facing STOMP destinations.
`run-local.sh` starts RabbitMQ and enables the relay by default; set `WS_RELAY_ENABLED=false` to use the in-memory
broker. An open socket is closed once its JWT expires (checked every
`app.websocket.expiry-sweep-ms`, default 15 s). Connection and subscription counts are logged by `WebSocketMetrics`; tokens and order
payloads are never logged.

Client: `RealtimeService` keeps the connection, ref-counts price subscriptions, drops ticks with an older `seq`,
reconnects with jittered exponential backoff (1 s to 30 s) and re-subscribes. The state is `live`, `reconnecting`, or `offline`
(after 30 s). REST stays the snapshot and fallback: while live, `/yall/stocks/{symbol}` and `/yall/home` are refreshed
every 30 s; otherwise every 2 s. The trade modal sends orders over the socket and disables confirmation unless live.

Migration note: the REST order endpoints are unchanged and still work. The stock page and trade modal use the socket;
the dashboard and portfolio pages still poll `/yall/home` and `/yall/portfolio`.

## Kafka event delivery

Kafka is an optional internal event bus, not the source of truth for balances, holdings, or trade history. PostgreSQL
remains authoritative. Successful fills are recorded in the PostgreSQL outbox in the same transaction as the trade,
then relayed to Kafka after commit. If Kafka is unavailable, the committed trade is not replayed; its outbox row is
retried. If Kafka is disabled, no outbox event is created and the existing direct STOMP/REST behavior remains active.
Events created while disabled are therefore not backfilled if Kafka is enabled later. The general application default
is Kafka off; `run-local.sh` enables it by default and starts the local broker. Set `APP_KAFKA_ENABLED=false` in `.env`
to run that script without Kafka.

To start the local KRaft broker manually (or for a host API started outside `run-local.sh`):

```bash
docker compose --profile kafka up -d kafka
```

For a host API, use `APP_KAFKA_ENABLED=true` and `KAFKA_BOOTSTRAP_SERVERS=localhost:9092`. `run-local.sh` supplies
these defaults automatically. `KAFKA_PARTITIONS` (default `6`) and `KAFKA_REPLICAS` (default `1`) control topic
provisioning. Replication factor `1` is intended for the single-node development broker. For Compose-hosted application
and broker, activate both profiles:
`APP_KAFKA_ENABLED=true docker compose --profile kafka --profile app up --build`; the server uses `kafka:19092` on
the Compose network.

The main trade topic is `trades.executed`. Its key is the account ID (currently the account's `user_id`), preserving
per-account ordering. Its versioned JSON payload contains the trade/account/user IDs, symbol, BUY/SELL type, decimal
quantity and prices, USD currency, UTC execution timestamp, event UUID, and correlation ID. Rejected/queued order state
events remain separate (`orders.placed`, `orders.rejected`, and `orders.cancelled`). Price ticks and triggered alerts
use `prices.ticks` and `alerts.triggered`. Failed processing is retried with bounded backoff and routed to a lowercase
`.dlt` topic such as `trades.executed.dlt`.

Consumers run inside the Spring Boot application in independent groups: client notifications
(`leap-notifications`), durable trade notifications (`leap-trade-notifications`), account-value snapshots (`leap-snapshots`), client portfolio updates
(`yall-street-portfolio-consumer`), conversational insights (`yall-street-insights-consumer`),
admin trade activity (`leap-admin-trading`), persistent audit (`leap-audit`), price alerts
(`leap-alerts`), and alert notifications (`leap-alert-notifications`). Duplicate event processing is tracked in
PostgreSQL. The portfolio consumer reads current committed account state and sends the authenticated user's
`/user/queue/portfolio`; clients then refresh existing account, holdings, transaction, and chart views without
changing the REST contracts. The Insights consumer uses the committed trade and current holdings to compose a
rule-based message, delivered only to that user's `/user/queue/insights`. The current app has no server-side
conversation persistence mechanism, so generated messages remain in the existing panel for the current page session.
Admin trade history is loaded from PostgreSQL; subsequent updates are delivered over the
Admin-authorized `/topic/admin/trades` STOMP destination. Delivery is at-least-once; consumers remain idempotent.

The Account Overview notification center stores only successfully executed trades. `TradeNotificationConsumer`
persists each notification in `trade_notifications` before sending it to the authenticated user's
`/user/queue/notifications`; the event UUID and consumer record prevent duplicate notifications. The client also
recovers missed WebSocket messages through `GET /yall/notifications?page=0&pageSize=20`, with older pages loaded
incrementally. `PUT /yall/notifications/{id}/read` and `PUT /yall/notifications/read-all` update only the signed-in
user's read state. These REST endpoints remain available when Kafka is disabled so stored history can still be read,
but no new Kafka-backed trade notifications are generated until `APP_KAFKA_ENABLED=true`. A WebSocket delivery failure
does not undo a committed trade; the notification remains in PostgreSQL and can be retrieved through REST.

Inspect trade events and consumer lag with the broker's bundled CLI:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic trades.executed --from-beginning \
  --property print.key=true --property key.separator=:

docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --all-groups --describe
```

Kafka operational metrics and outbox backlog gauges are exposed through Spring Boot Actuator at `/actuator/health` and
`/actuator/metrics` when enabled. If the broker is unreachable, check that it is healthy with
`docker compose --profile kafka ps`, confirm `KAFKA_BOOTSTRAP_SERVERS` matches the app's network location, and verify
`APP_KAFKA_ENABLED=true`. No Kafka management UI is required.

## Application flow

```text
Angular client --HTTP/JSON--> Spring controller -> service -> repository --JPA--> PostgreSQL
```

- `POST /yall/users/register` and `POST /yall/users/login` are public.
- `/yall/users/me`, `/yall/home`, `/yall/portfolio`, and order endpoints require a JWT.
- `POST /yall/orders/buy` and `POST /yall/orders/sell` accept `orderType: MARKET` or
  `orderType: LIMIT` with a positive `limitPrice`, using the authenticated user's account.
- `GET /yall/stocks` lists tracked companies; `GET /yall/stocks/{symbol}` and
  `GET /yall/stocks/{symbol}/history?range=` return stock details and chart history. Bad input
  returns `{code, message, details}` (`INVALID_SYMBOL`, `INVALID_RANGE`, `SYMBOL_NOT_FOUND`).
- The Angular route `/stocks/:symbol` is the stock details page, reached from the search bar
  or the On Your Horizon list.
- `GET /yall/hello/{username}` is a public health-check endpoint.

The token expires after 60 minutes. See `api-contract/trading-api.yaml` for the API contract.
