# Jenkins CI/CD

The root [`Jenkinsfile`](../Jenkinsfile) is a thin declarative pipeline. Every stage calls a script in
[`ci/scripts/`](../ci/scripts), so any stage can be reproduced on a developer machine. The pipeline runs on
**Linux and Windows agents**: it uses `isUnix()` to pick `sh` + the Bash script (`*.sh`) on Linux, or `bat` +
`powershell.exe` + the PowerShell script (`*.ps1`, same name) on Windows. No Bash, WSL or Docker is needed on Windows
for the build, test and reporting stages (see [Windows agents](#windows-agents)). CI uses its own
Compose file, [`ci/docker-compose.ci.yml`](../ci/docker-compose.ci.yml), and never touches the application's
`docker-compose.yml`, `run-local.sh` or any running dev service.

## Build environments (Windows and Linux)

One `Jenkinsfile` serves both agent types. The `AGENT_LABEL` build parameter selects the node, and the
`ci()` helper uses `isUnix()` to run the matching script:

| Label | OS / shell | Script set | Docker | Result |
|---|---|---|---|---|
| `linux-docker` (default) | Linux, Bash | `ci/scripts/*.sh` | required | Complete pipeline: build, unit tests, integration, optional services, security, packaging, smoke, E2E |
| `windows-native` | Windows, PowerShell | `ci/scripts/windows/*.ps1` | optional | Validate, frontend/backend/Insights build and unit tests. Container stages are skipped and reported by the **Unavailable Stages** stage (build description + console) |

Both sets produce the same artifacts and JUnit files: `.ci/reports/frontend-junit.xml`,
`server/target/surefire-reports/*.xml`, `.ci/reports/insights-junit.xml`, `.ci/frontend-dist.tgz`,
`server/target/team-skeleton.jar`. Paths (`CI_STATE_DIR`, `CI_REPORT_DIR`) are computed on the node with that
node's separator, so no Windows path reaches Linux or vice versa. Script failures propagate their exit code, and the
failure message names the exact file that ran (for example `ci\scripts\windows\build-insights.ps1`).
The Windows stage `Security & Dependencies` (Bash scanner) is reported as unavailable on Windows. If Docker is
missing and Kafka/RabbitMQ/Insights services or E2E were requested, the build fails instead of silently
passing. `DEPLOY_TO_AWS` stays off by default, is Linux/trusted-branch only, and is never run by CI validation.

### Node configuration

Per node (**Manage Jenkins → Nodes → node → Configure**):

| Setting | `linux-docker` | `windows-native` |
|---|---|---|
| Labels | `linux-docker` | `windows-native` |
| Remote root directory | `/var/lib/jenkins-agent` | `C:\jenkins` |
| Launch method | SSH (see below) | Inbound agent / service (the controller itself may be this node) |
| Environment variables (Node properties) | `JAVA_21_HOME=/usr/lib/jvm/java-21-openjdk`, `CI_PYTHON_EXE=/usr/bin/python3.12` | `JAVA_21_HOME=C:\Program Files\Java\jdk-21`, `CI_PYTHON_EXE=C:\Python312\python.exe` |
| Tools on PATH | git, curl, Maven 3.8+, Node ≥ 22.22.3, Docker Engine + Compose v2, approved Trivy and Gitleaks | git, Maven 3.8+, Node ≥ 22.22.3, `tar.exe`, Windows PowerShell 5.1+ |

`CI_PYTHON_EXE` is optional: without it the scripts look for 3.12, 3.13, 3.11, 3.10, then any other supported
interpreter. The scripts never fall back silently from an explicit `CI_PYTHON_EXE`.

### Security scanner provisioning (Linux)

`ci/scripts/install-security-tools.sh` installs the scanners **user-locally** (no sudo) under `${CI_TOOLS_DIR:-$HOME/.ci-tools}`:
`bin/gitleaks`, `bin/trivy`, and `bin/pip-audit` (a symlink into its own virtual environment). It detects OS/CPU
(Linux x86_64/aarch64), is idempotent (skips tools already at the approved version), and takes a lock so concurrent
builds do not collide. Approved versions and SHA-256 hashes live in `ci/scripts/security-tools.env`
(Gitleaks 8.21.2, Trivy 0.69.3, pip-audit 2.7.3); an archive that does not match the pinned hash, or the upstream
`*_checksums.txt`, is rejected. TLS verification is never disabled; proxies and corporate CAs are honoured through
`https_proxy`, `SSL_CERT_FILE`, `CURL_CA_BUNDLE` and pip's index settings. pip-audit's own PyPI packages are version-pinned
but not hash-pinned.

`lib.sh` prepends `$CI_TOOLS_DIR/bin` to PATH for every CI script, so Jenkins finds the scanners without node PATH
changes. The **Security Tool Preflight** stage (`security-preflight.sh`, right after Validate Environment) installs
missing tools, verifies versions, refreshes the Trivy databases only when stale, and **fails the build early** if
anything is missing (`.ci/reports/security-preflight.txt`). Set `CI_SKIP_TOOL_INSTALL=true` on the node to
check without installing (e.g. air-gapped agents where an administrator pre-installs the tools).

Trivy databases (`db/`, `java-db/`) are cached in `$TRIVY_CACHE_DIR` (default `$CI_TOOLS_DIR/cache/trivy`, outside the
workspace) and shared between builds with an advisory `flock`. The scan passes `--skip-db-update` when the cache is
within its `NextUpdate` time. Trivy scans `server/pom.xml` (Maven dependency tree) and `server/target/team-skeleton.jar`
(Spring Boot JAR with nested libraries) and the two reports are merged. pip-audit audits `insights/requirements.txt`
including transitive dependencies. Its JSON is `{"dependencies": [...], "fixes": []}`; the earlier "invalid report" was
the validator expecting a bare list. Failure classes are reported separately: `scanner-missing`, `scanner-timeout`,
`scanner-execution-failed`, `invalid-report`, network/rate-limit reasons, and (separately) vulnerability findings,
which fail the build. Redacted stderr logs are archived in `.ci/reports/security-logs/`.

Gitleaks runs with redaction enabled. If it is unavailable, the built-in pattern scan still runs, but it is explicitly
reported as reduced coverage and makes the security result **UNSTABLE**. Full coverage therefore requires an
approved Gitleaks installation as well as npm audit, pip-audit, and Trivy. Windows retains its existing unavailable
security-stage behavior; Windows build/test compatibility and parameters are unchanged.

For a Linux agent where approved packages are not yet provisioned, the administrator must configure the approved
repository/tool installation, then run the checks above as the Jenkins agent account. Do not run scanner installers
from the pipeline or modify system-wide dependencies from a build.

### Python compatibility

`insights/requirements.txt` pins `pydantic==2.10.6` (`pydantic-core` 2.27, built with PyO3), which supports
CPython **3.10 – 3.13**; `insights/Dockerfile` uses 3.12. Python **3.14 is rejected** before any install (Build #9
failed there). Python **3.12** is preferred. The check is not bypassed (`PYO3_USE_ABI3_FORWARD_COMPATIBILITY` is
refused in CI). The virtualenv is stamped with the interpreter path and version and rebuilt when either changes.
Pins are unchanged.

### Linux agent over SSH

1. Install prerequisites (Amazon Linux 2023 / dnf shown; **review and run with your own privileges, CI never runs
   these**):
   ```bash
   sudo dnf install -y java-21-amazon-corretto-devel git maven docker python3.12 python3.12-pip   # Amazon Linux 2023
   sudo dnf install -y docker-compose-plugin || sudo mkdir -p /usr/local/lib/docker/cli-plugins   # if the plugin package is absent, install Compose v2 from Docker's release page
   sudo systemctl enable --now docker
   ```
   Debian/Ubuntu: `sudo apt-get install -y openjdk-21-jdk git maven python3.12 python3.12-venv curl docker.io docker-compose-v2`
   (RHEL/Fedora: `sudo dnf install -y java-21-openjdk-devel git maven python3.12 docker-ce docker-compose-plugin`).
2. Create a dedicated user: `sudo useradd -m -s /bin/bash jenkins`; add `~jenkins/.ssh/authorized_keys` with the
   controller's public key.
3. Docker permission: `sudo usermod -aG docker jenkins` (re-login). **Membership in `docker` is root-equivalent on
   that host**: use a dedicated/disposable VM, build only trusted branches (not fork PRs), and do not put other
   workloads on it. The pipeline never prunes system-wide.
4. In Jenkins add an **SSH Username with private key** credential, then create the node with launch method
   *Launch agents via SSH* and **Host Key Verification Strategy = Known hosts file** (or manually trusted).
   Do not choose *Non verifying*. Install a JRE 17/21 for the agent process.
5. Do not change firewall or SELinux settings for CI; the stack binds only to `127.0.0.1` ports.

### Windows controller / node

Install Jenkins (LTS, Java 21 or 17), Git for Windows, JDK 21, Node 22.22.3+, Maven, Python 3.12 (with the `py`
launcher) and make sure `powershell.exe`, `tar.exe`, `mvn.cmd` and `npm.cmd` are on the service account's PATH.
Label the node `windows-native`. Without Docker the container stages are reported as unavailable.

### Running builds

- Linux: **Build with Parameters** → `AGENT_LABEL=linux-docker` (default). Optional flags as before.
- Windows: `AGENT_LABEL=windows-native`. Optional service flags must stay off (they need Docker).
- Locally on Linux, scripts run directly (see Local validation). Windows scripts:
  `powershell -NoProfile -ExecutionPolicy Bypass -File ci\scripts\windows\build-insights.ps1`.

### Reviewing results

Test results: *Test Result* on the build page (frontend, Java surefire, Python, integration, optional, smoke JUnit).
Artifacts: `.ci/frontend-dist.tgz`, `team-skeleton.jar`, `.ci/reports/**` including `images.txt` / `images.env`
(build-specific image names, ids and creation time) and, on failures, `integration-compose-logs.txt`,
`integration-server-jar.log`, `smoke-compose-logs.txt`. Delivery is at-least-once with duplicate suppression
(outbox + event ids); exactly-once is not claimed.

Security reports are always published under `.ci/reports/`: `security-summary.txt`, `secret-scan.json`,
`npm-audit.json`, `pip-audit.json`, and `java-dependency-audit.json`. Each JSON file records the scanner/version,
execution and coverage status, severity counts, and the validated scanner report; secret values are removed from
the Gitleaks report. The existing policy blocks secrets, any pip-audit vulnerability, and HIGH/CRITICAL npm or Java
findings. Lower npm/Java severities remain reported but do not change the existing thresholds. Operational gaps,
including an unavailable database, invalid report, restricted network, or use of the reduced-coverage secret
fallback, mark the build UNSTABLE rather than successful. Jenkins' Security stage allows up to 25 minutes for
bounded provisioning and scanner/database work.

## Architecture

```
Checkout → Validate Environment → Build (frontend ‖ backend ‖ insights)
        → Integration Tests → Optional Services → Security → Docker Packaging
        → Smoke Test → E2E → Deploy to AWS (opt-in)        post: reports + cleanup
```

| Stage | Script | What it does |
|---|---|---|
| Checkout | (Jenkinsfile) | Checks out the commit, records commit hash, build number, `IMAGE_TAG=<sha8>-<build>` and a unique `CI_PROJECT=yallci-<build>-<job-slug>-<job-hash>`. Computes `IS_TRUSTED` (not a PR and branch is `main` or `release/*`). |
| Validate Environment | `validate-env.sh` / `.ps1` | Reports **all** missing prerequisites at once: required files, git, curl (Linux), Java 21, Maven, Node.js, npm, Python ≥ 3.9, tar (Windows), Docker daemon, Compose v2 (Docker is a warning on Windows). |
| Build / frontend | `build-frontend.sh` | `npm ci` from the lockfile, lint (only if an Angular `lint` target exists – none today, logged), `ng test --no-watch` with a JUnit report, production build, archive `.ci/frontend-dist.tgz`. If Node < 22.22.3 it fetches a pinned Node through `npm exec`, as `run-local.sh` does. |
| Build / backend | `build-backend.sh` | Java 21, `mvn clean package` (unit tests, JUnit published, `team-skeleton.jar` archived). `*PipelineTest` (embedded Kafka) runs in Integration Tests. |
| Build / insights | `build-insights.sh` | Isolated venv, `requirements-dev.txt`, pytest + JUnit, uvicorn startup check on `/ready`. |
| Integration Tests | `integration-tests.sh` | Ephemeral PostgreSQL 16 (tmpfs, loopback, random port). Runs the Kafka pipeline test, migrates + validates the **production** Flyway set on a scratch DB, boots the jar with the `dev` profile and runs `api_checks.py` (auth, trading, balance/position/trade consistency, idempotent replay, STOMP over `/ws`, logout), then SQL invariants. |
| Optional Services | `optional-services.sh` | Only when a flag is on. Starts Kafka / RabbitMQ / Insights and re-runs API checks with the matching app settings; verifies outbox drain, topics, STOMP relay. Any failure fails the stage. |
| Security | `security-scan.sh` | Redacted Gitleaks scan (built-in patterns as a clearly incomplete fallback), `npm audit --omit=dev`, isolated pinned pip-audit over Insights requirements (including transitive dependencies), and Trivy over the resolved Maven project and packaged JAR. Machine-readable reports and a severity/status summary are archived for pass, findings, and incomplete runs. Missing/failed scanners or invalid reports make the build UNSTABLE; blocking findings preserve the FAILURE gate. |
| Docker Packaging | `docker-package.sh` | `docker compose config` for both Compose files, `bash -n run-local.sh`, builds `yall-street-server` and `yall-street-insights` tagged `<sha8>-<build>`. Nothing is pushed. |
| Smoke Test | `smoke-test.sh` | Starts the CI stack from the built images, polls health with bounded retries (no fixed sleeps), checks Flyway count, frontend dist over HTTP, PostgreSQL, API checks, optional services. |
| E2E | `e2e-tests.sh` | Runs `npm run e2e` if defined. The repo has no E2E suite, so enabling `RUN_E2E_TESTS` currently fails with a clear message instead of passing silently. |
| Deploy to AWS | `deploy-aws.sh` | See [Deployment](#deployment-and-rollback). |
| post | `cleanup.sh` | Always runs. Removes only containers, networks, volumes and images labelled with this build's `CI_PROJECT`. |

### Mapping of build parameters to application configuration

| Parameter (default) | Effect |
|---|---|
| `ENABLE_KAFKA` (false) | Kafka container + `APP_KAFKA_ENABLED=true`, `KAFKA_BOOTSTRAP_SERVERS` |
| `ENABLE_RABBITMQ` (false) | RabbitMQ (STOMP) container + `WS_RELAY_ENABLED=true`, `WS_RELAY_HOST/PORT/LOGIN/PASSCODE` |
| `ENABLE_ADVANCED_INSIGHTS` (false) | Insights service + `PYTHON_INTELLIGENCE_ENABLED=true`, `PYTHON_INTELLIGENCE_URL` |
| `RUN_INTEGRATION_TESTS` (true) | PostgreSQL/Flyway/API/STOMP integration tests, including the embedded-Kafka `*PipelineTest` suite |
| `RUN_E2E_TESTS` (false) | E2E stage |
| `DEPLOY_TO_AWS` (false) | Deploy stage; approved branches only, manual approval |
| `PARALLEL_BUILDS` (true) | Disable on small agents to build sequentially |

No new application flags are introduced; defaults match the application (all optional services off).

### Safety properties

- Secrets (`JWT_SECRET`, DB password, relay passcode) are generated per build into `.ci/ci.env` (mode 0600) and
  deleted in cleanup. Nothing is committed.
- Market data points at an unreachable local URL with a placeholder key, so CI never calls Fauxnance or any real
  broker. Trades only touch the ephemeral CI database seeded with demo data.
- Fixed host ports are never used; Compose project names are unique per build.
- AWS credentials are bound only inside the deploy stage, after the trust check and manual approval.

## Windows agents

Jenkins may run on a Windows VM (the first Windows build failed with
`java.io.IOException: CreateProcess error=2` from `BourneShellScript.launchWithCookie`, because the old Jenkinsfile
used `sh`, which needs `/bin/sh`). Every `sh` use was replaced:

| Unix-specific item (audit) | Windows handling |
|---|---|
| `sh` steps in the Jenkinsfile (`ci()` helper) | `isUnix()` ? `sh` : `bat` → `powershell.exe -NoProfile -ExecutionPolicy Bypass -File ci\scripts\<name>.ps1` |
| `rm -rf .ci && mkdir -p`, `git rev-parse`, `md5sum` in Checkout | Pipeline steps (`deleteDir`, `writeFile`), `capture()` helper (`sh`/`bat`), Groovy hash |
| `ci/scripts/*.sh` (Bash, `set -Eeuo pipefail`, `trap`, `source`) | Equivalent `ci/scripts/*.ps1` + shared `lib.ps1` (`try/finally` instead of `trap`) |
| `./mvnw` / `mvn` | `server\mvnw.cmd` if present, else `mvn` (Linux: `server/mvnw` if executable, else `mvn`). The repository has no wrapper today. |
| `node_modules/.bin/ng`, `npm` shims, `readlink`, `printf` shim | `node node_modules\@angular\cli\bin\ng.js` (no `.cmd` shims); a pinned Node fallback runs `npm-cli.js` with that Node |
| `python3`, `venv/bin/activate`, `venv/bin/python`, `kill`, `&` | `python`/`python3`/`py -3`, `venv\Scripts\python.exe`, `Start-Process` + `taskkill /T /F` |
| `curl`, `grep`, `awk`, `sed`, `tail`, `find`, `wc`, `tr`, `/dev/tcp` | `Invoke-WebRequest`, `Select-String`, `Get-Content -Tail`, `Get-ChildItem`, `TcpClient` |
| `tar` for `frontend-dist.tgz` | `tar.exe` (ships with Windows 10 1803+/Server 2019+) |
| `/dev/null` Compose env file, `/tmp`, `$$`, `umask 077` | Empty `.ci\empty.env`, workspace `.ci\` directory, `$PID`, per-build random secrets in `.ci\ci.env` (deleted by cleanup) |
| `bash -n run-local.sh` (Docker Packaging) | Linux only; Windows logs that it is not applicable |
| `post { always }` cleanup (`rm -rf`, docker label cleanup) | `cleanup.ps1`; same build-scoped label filtering |

**Early environment verification** (`Validate Environment`, right after checkout) reports every gap at once:
Git, Java 21, Maven (wrapper or `mvn`), Node.js, npm, Python ≥ 3.9, `tar`, required repository files, and Docker.
Docker is only a **warning** on Windows.

**What runs without Docker on Windows**: Angular install/lint/test/build, Spring Boot unit tests + jar, Python Insights
tests + startup check, the embedded-Kafka `*PipelineTest`, the security scan, JUnit/artifact publishing and cleanup.

**What needs Docker** (PostgreSQL/Kafka/RabbitMQ containers): the database part of *Integration Tests* (Flyway,
API/STOMP checks, ledger invariants), *Docker Packaging* and *Smoke Test*, and *Optional Services*. On a Windows agent
without Docker these scripts exit with code 3 and the Jenkinsfile marks the stage **UNSTABLE** with a clear message
(they are never reported green); tick `REQUIRE_DOCKER_STAGES` to make that a failure. If you explicitly enable
`ENABLE_KAFKA` / `ENABLE_RABBITMQ` without Docker the stage **fails**. Failing tests, lint, audits and build errors
always fail the build on both platforms. The Kafka, RabbitMQ and advanced-insights flags
(`APP_KAFKA_ENABLED`, `WS_RELAY_ENABLED`, `PYTHON_INTELLIGENCE_ENABLED`) are unchanged and default to off.

Windows agent setup: install Git for Windows, JDK 21, Node.js ≥ 22.22.3, Python 3.9+ (on `PATH`; the `py` launcher
works), and optionally Docker Desktop with Linux containers. Run the Jenkins agent service as a user whose `PATH`
contains these tools (restart it after installing). Keep the workspace path short or enable Windows long paths
(`git config --system core.longpaths true` and the `LongPathsEnabled` registry setting) because of `node_modules`.

## Required Jenkins plugins

Pipeline (`workflow-aggregator`), Pipeline: Declarative, Pipeline: Multibranch, Branch API, Git, GitHub,
GitHub Branch Source, Credentials, Credentials Binding, JUnit, Timestamper, Pipeline: Input Step.
The list used for the optional local Jenkins is in [`ci/jenkins/plugins.txt`](../ci/jenkins/plugins.txt).
Optional: Build Timeout, Workspace Cleanup.

## Jenkins agent requirements

- Linux (full pipeline with Docker) or Windows 10/Server 2019+ with PowerShell 5.1+ (see [Windows agents](#windows-agents)); ≥ 4 GB RAM free for a build (set `PARALLEL_BUILDS=false` on small agents), ~6 GB disk.
- Java 21 (`JAVA_HOME` or in `PATH`), Maven 3.8+, Git, curl.
- Node.js ≥ 22.22.3 (or 24.15+); otherwise npm must be present and registry reachable for the pinned fallback.
- Python 3.9 – 3.13 with `venv` (3.12 preferred; 3.14 unsupported). Set `CI_PYTHON_EXE` per node.
- Linux: Docker Engine and the **Docker Compose v2 plugin installed system-wide** (`/usr/libexec/docker/cli-plugins/`
  or `/usr/local/lib/docker/cli-plugins/`), usable by the `jenkins` user.
- Optional: `gitleaks`, `pip-audit`, `trivy` or OWASP Dependency-Check CLI (used when present), `aws` CLI v2 (deploy only).

### Security scanner provisioning

The pipeline does not install scanners at runtime. Provision pinned versions on the approved Linux agent image,
preferably through the organization's package/artifact mirror, and verify release checksums/signatures where the
upstream publishes them. Use the upstream installation guides for [Gitleaks](https://github.com/gitleaks/gitleaks#installing),
[pip-audit](https://pypi.org/project/pip-audit/), [Trivy](https://trivy.dev/latest/getting-started/installation/),
and [OWASP Dependency-Check](https://owasp.org/www-project-dependency-check/). For pip-audit, install into an
agent-managed virtual environment and expose its `bin` directory on the Jenkins agent's `PATH`, for example:

```bash
python3 -m venv /opt/ci-tools/pip-audit
/opt/ci-tools/pip-audit/bin/pip install 'pip-audit==<organization-approved-version>'
```

Replace the placeholder with a version approved by the organization.
At the time of this pipeline audit, Gitleaks and pip-audit were unavailable, so the built-in secret-pattern scan
and npm audit were used, while Python and Maven dependency scans were skipped. The archived security summary must
be checked for `INCOMPLETE` coverage; skipped checks are not equivalent to a clean result, and Jenkins marks the
build unstable. Do not replace these scanners with broad exclusions, runtime downloads, or disabled checks.

Docker access is root-equivalent. Run untrusted pull requests only on a dedicated, disposable agent, or restrict PR
builds to forks of collaborators (see below).

## Credentials

| ID | Type | Used for |
|---|---|---|
| `github-token` (any ID) | Username + PAT, or GitHub App | Branch Source scanning and checkout (read-only repo scope; `admin:repo_hook` only if Jenkins manages webhooks) |
| `yall-aws-deploy` | Username with password (access key id / secret) | Deploy stage only. Prefer an instance role if the agent has one. |

Non-secret deploy settings (`AWS_REGION`, `AWS_ECR_SERVER_REPOSITORY`, `AWS_HEALTH_URL`, optional
`AWS_ECR_INSIGHTS_REPOSITORY`) go in the job/folder environment, not in git.

## Multibranch pipeline setup (Jenkins web UI)

1. **New Item** → name `yall-street` → **Multibranch Pipeline** → OK.
2. **Branch Sources** → **Add source** → **GitHub**. Select the credentials, set repository
   `neueda-kestrel/Team-9---Leap-Run-3`.
3. **Behaviours**: *Discover branches* (all), *Discover pull requests from origin* (merging the PR with the
   target), *Discover pull requests from forks* with trust **Nobody** (or **Contributors**). Never *Everyone* on an
   agent with Docker access.
4. **Build Configuration**: Mode *by Jenkinsfile*, script path `Jenkinsfile`.
5. **Scan Multibranch Pipeline Triggers**: periodic scan (e.g. 1 day) as a webhook fallback.
6. Save; Jenkins scans and creates a job per branch/PR.

## Webhook

GitHub → repository **Settings → Webhooks → Add webhook**: Payload URL `https://<jenkins-host>/github-webhook/`,
content type `application/json`, events *Pushes* and *Pull requests*. The Jenkins host must be reachable from
GitHub; if it is on a private network, rely on periodic scans or *Build Now*.

## Triggering builds manually

Open the branch job → **Build with Parameters** (first run on a branch may only show **Build Now**; the
parameters appear after it). For full Linux integration testing, set `RUN_INTEGRATION_TESTS=true` and enable
`ENABLE_KAFKA=true`, `ENABLE_RABBITMQ=true`, and `ENABLE_ADVANCED_INSIGHTS=true`. The first parameter runs
PostgreSQL/Flyway/API/STOMP checks and the embedded Kafka pipeline tests; the other three start the external
Kafka, RabbitMQ STOMP, and Python Insights services respectively. Docker Engine and Compose v2 must be usable by
the Jenkins user. Use a dedicated disposable Linux agent for untrusted PRs because Docker access is root-equivalent;
set `PARALLEL_BUILDS=false` on agents with limited memory. These test parameters do not grant deployment trust or
enable AWS deployment.

### Why Integration Tests / Optional Services can show as skipped

- **Integration Tests** run only when `RUN_INTEGRATION_TESTS=true` (default) **and** `dockerUsable()` is true on the
  node (`docker info` and Compose v2 succeed for the Jenkins user). Otherwise the **Unavailable Stages** stage lists
  them; check the `docker=` value in the "Commit ... | docker=" console line of the first stage.
- **Optional Services** run only when at least one of `ENABLE_KAFKA`, `ENABLE_RABBITMQ`, `ENABLE_ADVANCED_INSIGHTS`
  is true; all default to false, so a skip is expected on default builds.
- Locally: `bash ci/scripts/integration-tests.sh` (PostgreSQL) and `ENABLE_KAFKA=true ENABLE_RABBITMQ=true bash
  ci/scripts/optional-services.sh` (Kafka/RabbitMQ), with Java 21 selected.

### Market hours and trading checks

`MarketHoursService` reads time from an injected `java.time.Clock` (the production bean is `Clock.systemUTC()`), so
unit tests use fixed clocks. Orders are validated for buying power/shares when queued while the market is closed
(409 `INSUFFICIENT_FUNDS`/`INSUFFICIENT_SHARES`, nothing queued) and again when the queued order executes. The API
smoke checks are valid in both sessions: new users start with $100,000, so the "unaffordable" check orders more than
that and expects 409 in any session, while the funded BUY check accepts 201 EXECUTED (open) or 202 PENDING (closed)
and asserts cash/position consistency for each.

For a standalone Pipeline job, Jenkins may not populate `BRANCH_NAME`. Checkout branch identification then falls
back to the SCM checkout's `GIT_BRANCH` (for example `origin/main`) and normalizes only known ref prefixes.
Pull requests remain untrusted through the `CHANGE_ID` guard, and only exact `main` or `release/*` branch names
are trusted. If Jenkins supplies no branch metadata, the build remains `n/a` and untrusted.

## Local validation

On Windows (PowerShell, from the repo root; no Bash needed):

```powershell
$env:CI_PROJECT = "yallci-local-$PID"; $env:IMAGE_TAG = 'local-1'; $env:BUILD_NUMBER = '1'
foreach ($s in 'validate-env','build-backend','build-insights','build-frontend','integration-tests','security-scan','docker-package','smoke-test') {
  powershell -NoProfile -ExecutionPolicy Bypass -File "ci\scripts\$s.ps1"; if ($LASTEXITCODE -ne 0) { "$s exited $LASTEXITCODE"; break }
}
powershell -NoProfile -ExecutionPolicy Bypass -File ci\scripts\cleanup.ps1   # always run, even after failures
```

On Linux:

From the repo root (use a clean copy if a dev stack is running; CI uses ephemeral ports, but builds replace
`server/target`):

```bash
export CI_PROJECT=yallci-local-$$ IMAGE_TAG=local-1 BUILD_NUMBER=1
bash ci/scripts/validate-env.sh
bash ci/scripts/build-backend.sh
bash ci/scripts/build-insights.sh
bash ci/scripts/build-frontend.sh
bash ci/scripts/integration-tests.sh
bash ci/scripts/security-scan.sh
bash ci/scripts/docker-package.sh
bash ci/scripts/smoke-test.sh
bash ci/scripts/cleanup.sh            # always run, even after failures
ENABLE_KAFKA=true bash ci/scripts/optional-services.sh   # optional
```

Reports land in `.ci/reports/` (git-ignored). Jenkinsfile syntax can be checked with the Jenkins
*Declarative Linter* (`POST /pipeline-model-converter/validate`) or the "Replay" editor.

## Local Jenkins (optional)

A Jenkins may already exist on your VM (this repo's VM runs one on port 8080); use it where possible. For an
isolated one see [`ci/jenkins/`](../ci/jenkins): it is separate from the application Compose file, uses a
persistent named volume, and does **not** mount the Docker socket by default (see the README there for the
trade-offs).

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `Environment validation failed: ...` | Install the listed tool; the message lists all gaps. |
| `Compose v2 not found` | Install the `docker-compose-plugin` system-wide for the `jenkins` user. |
| Frontend: `Cannot find native binding` | npm ran with the wrong Node; ensure Node ≥ 22.22.3 or let the pinned fallback run. |
| JVM / esbuild killed (OOM) | Set `PARALLEL_BUILDS=false`; free memory on the agent. |
| `Python 3.14 ... not supported` / `No supported Python` | Install Python 3.12 and set `CI_PYTHON_EXE` in the node's environment variables. |
| `Java 21 is required` | Set `JAVA_21_HOME` in the node's environment variables (Linux and Windows paths differ per node). |
| `The Docker daemon is not reachable` / `permission denied` on docker.sock | Add the agent user to the `docker` group (security implications above), restart the agent. |
| Build says `UNAVAILABLE ... no usable Docker` | Expected on Windows without Docker; use `AGENT_LABEL=linux-docker` for the full pipeline. |
| Stuck in "Waiting for next available executor" | No online node carries the `AGENT_LABEL` value. |
| Port conflicts | CI never uses fixed ports; check for leftovers: `docker ps --filter label=com.yallstreet.ci.project`. |
| Stage fails with `[ci] ERROR` | The first such line is the root cause; compose logs are dumped on smoke/integration failures. |
| Leftover resources | `CI_PROJECT=<yallci-...> bash ci/scripts/cleanup.sh` (Windows: `$env:CI_PROJECT='<yallci-...>'; ci\scripts\cleanup.ps1`) |
| Windows: `CreateProcess error=2 ... BourneShellScript` | An old Jenkinsfile (using `sh`) is running; use the current one, which selects `bat`/PowerShell via `isUnix()`. |
| Windows: stage UNSTABLE "Docker is not available" | Install Docker Desktop (Linux containers) on the agent, or accept the UNSTABLE result; tick `REQUIRE_DOCKER_STAGES` to fail instead. |
| Windows: `Java 21 not found` / tool not found | Install it and restart the Jenkins agent service so it picks up the new `PATH`; or set `JAVA_21_HOME`. |
| `DEPLOY_TO_AWS` rejected | Only `main` / `release/*`, never PRs. |

## CI resource cleanup

`cleanup.sh` runs in `post { always }` (also after failures and timeouts) on Linux nodes. It removes only
containers, networks, volumes and images carrying this build's `CI_PROJECT` label (`yallci-<build>-<jobhash>`),
the per-build secrets file and temporary run directories. It refuses other project names and never runs
`docker system prune`. Windows nodes create no containers; the workspace is reclaimed by Jenkins.

## Deployment and rollback

GitHub Actions is the configured AWS deployment authority and triggers automatically on pushes to `main`. Jenkins is
not configured as an automatic deployer; enabling both paths would allow competing releases. The Jenkins AWS stage
below is a manual, optional hook only, and is not wired to the AWS stack in this repository.

The repository contains **no AWS infrastructure definition** and the architecture audit marks the app as not
deployment-ready, so deployment is disabled and nothing is provisioned. `deploy-aws.sh` / `deploy-aws.ps1` only work against
infrastructure that already exists. Prerequisites:

1. An existing ECR repository (tag immutability recommended) → `AWS_ECR_SERVER_REPOSITORY`.
2. A runtime (ECS/EC2/EKS) and an infra-owned `ci/deploy/rollout.sh` that receives `SERVER_IMAGE_URI`
   (and `INSIGHTS_IMAGE_URI`). It is intentionally not shipped.
3. A public/VPC HTTPS health URL → `AWS_HEALTH_URL`.
4. Production secrets (`JWT_SECRET`, DB, `FAUXNANCE_API_KEY`) managed in the runtime (e.g. Secrets Manager), not
   in Jenkins or git.
5. Credential `yall-aws-deploy` with least privilege (ECR push to that repository, rollout permissions).

Flow: trusted branch → `DEPLOY_TO_AWS` → manual approval → push immutable tag `<sha8>-<build>` (existing tags
are never overwritten) → rollout → health check.

**Rollback**: re-run the rollout with the previous known-good tag (find it in ECR or the previous successful
build's `IMAGE_TAG`); Flyway migrations are forward-only, so roll back schema changes with a new corrective
migration, never by editing applied ones.

## Known repository issue

A Python `.venv/` is committed to git. CI ignores it (it builds its own venv); removing it is recommended in a
separate change.

## CI performance and diagnostics

- Every `ci/scripts/*.sh` run is wrapped by the Jenkinsfile `ci()` helper: wall-clock seconds go to `.ci/reports/stage-timings.csv` and CPU/memory snapshots (`ci/scripts/diagnostics.sh`, read-only) to `.ci/reports/resource-diagnostics.log`; both are archived.
- Build stage runs in parallel only on agents with >= 4 CPUs and >= 6 GiB available memory; otherwise sequentially (log line `Agent resources: ...`).
- Caches: `~/.m2` (go-offline skipped when `pom.xml` is unchanged), `~/.npm` plus `node_modules` (skipped when `package-lock.json`/Node are unchanged), and Angular's `.angular/cache` (`NG_PERSISTENT_BUILD_CACHE=1`, because `CI=true` disables it by default).
- Test hangs: `server/src/test/resources/junit-platform.properties` sets JUnit default timeouts and Surefire kills a forked JVM after 900 s. The "Discovered N junit-platform.properties" warning comes from Kafka `*-test.jar` dependencies; the project's own file is first on the classpath and wins.
- Agent flapping offline: check `resource-diagnostics.log` for low `MemAvailable`, no swap and PSI memory pressure before changing agent configuration.
