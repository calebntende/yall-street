# Security remediation report – Jenkins build #17

Source reports: `.ci/reports/*` (Gitleaks `secret-scan.json`, `npm-audit.json`, `pip-audit.json`, `java-dependency-audit.json` = Trivy).

## Before / after

| Scanner | Before (#17) | After | Notes |
|---|---|---|---|
| Gitleaks | 3 | 1 | Remaining one is a developer-local, git-ignored `.env` (see below) |
| npm audit | 0 | 0 | No change |
| pip-audit | 9 | 0 | starlette ×7, anyio ×2 |
| Trivy (raw, pom + JAR) | 325 (22 C / 125 H / 142 M / 36 L) | 6 (4 C / 0 H / 2 M / 0 L) | |
| Trivy (deduplicated) | 163 CVE/package pairs (pom 163, JAR 162 – identical tree) | **3** | all fixed only in Spring Framework 7.0.9 |

## Gitleaks

| Finding | Verdict | Action |
|---|---|---|
| `.ci/ci.env:2` | False positive – per-build random secrets written by `ci/scripts/lib.sh` (0600, git-ignored, deleted by cleanup) | Path allow-listed in `.gitleaks.toml` |
| `api-contract/sa-contract_example.yaml:108` | False positive – example `idempotencyKey` UUID | Exact value allow-listed in `.gitleaks.toml` |
| `.env:4` | **Genuine credential** (Fauxnance API key) in a developer's working copy; never committed (git-ignored, absent from history) | Deliberately **not** suppressed. Manual: rotate the key if the file was ever shared/copied/uploaded; on Jenkins agents the file should not exist in the workspace |

No tracked file contains hardcoded credentials (`DB_PASSWORD`, `JWT_SECRET`, `WS_RELAY_PASSCODE`, `FAUXNANCE_API_KEY` are all read from environment/`.env`/per-build generated values). `ci/tests/test_security_report.py` holds dummy redaction fixtures and is allow-listed.

## Dependency changes

| Component | Before | After | Type |
|---|---|---|---|
| Spring Boot parent | 3.3.5 (EOL) | 3.5.16 (latest 3.5.x, Java 21 retained) | direct (BOM) |
| Spring Framework / Security / Data / Kafka / Actuator / Micrometer / reactor-netty / Flyway 11.7.2 / logback / spring-retry | 6.1.14 / 6.3.4 / … | 6.2.19 / 6.5.11 / … via Boot BOM | transitive (BOM) |
| tomcat-embed-core | 10.1.31 | 10.1.63 (`tomcat.version`) | transitive, BOM property override |
| netty | 4.1.114 | 4.1.142.Final (`netty.version`) | transitive, BOM property override |
| jackson | 2.17.2 | 2.21.10 (`jackson-bom.version`) | transitive, BOM property override |
| postgresql | 42.7.4 | 42.7.15 (`postgresql.version`) | direct (BOM-managed), override |
| log4j-api | 2.23.1 | 2.25.6 (`log4j2.version`) | transitive, BOM property override |
| lz4-java | org.lz4 1.8.0 | at.yawk.lz4 1.11.4 | transitive of kafka-clients, `dependencyManagement` |
| snappy-java | 1.1.10.5 | 1.1.10.12 | transitive of kafka-clients, `dependencyManagement` |
| kafka-clients | 3.7.1 | 3.9.2 (BOM) | transitive |
| fastapi | 0.115.12 | 0.135.4 | direct |
| starlette | 0.46.2 (implicit) | 1.10.0 (now pinned) | transitive → pinned |
| anyio | 4.12.1 (implicit) | 4.16.0 (now pinned) | transitive → pinned |

Only Boot-supported version properties are used for overrides; remove each once a Boot release manages a fixed version.

Other required changes:
- **Python minimum raised 3.9 → 3.10** (starlette ≥ 1.0 requires it): `insights/Dockerfile` → `python:3.12-slim`, `PY_MIN_MINOR` in `ci/scripts/lib.sh` and `ci/scripts/windows/lib.ps1`, README/docs. `install-security-tools.sh` now rebuilds the pip-audit venv if its interpreter is < 3.10 (pip-audit resolves requirements with its own interpreter).
- **Flyway CLI plugin 10.10.0 → 11.7.2** in `integration-tests.sh/.ps1` and `run-local.sh` (must match the Boot-managed Flyway; 10.10.0 crashed with `IncompatibleClassChangeError`).
- Jenkinsfile unchanged: scanners, thresholds, timeouts, diagnostics, packaging, smoke tests and `post { always { archiveArtifacts '.ci/reports/**' } }` are preserved.

## Remaining findings (3 unique, 6 raw) – no fix on the supported 3.5.x line

| Package | CVE | Severity | Fixed in |
|---|---|---|---|
| spring-webmvc 6.2.19 | CVE-2026-47884 (RCE) | Critical | 7.0.9 |
| spring-webmvc 6.2.19 | CVE-2026-47890 | Critical | 7.0.9 |
| spring-web 6.2.19 | CVE-2026-59281 | Medium | 7.0.9 |

6.2.19 is the newest 6.2.x. Fix requires Spring Framework 7 / Spring Boot 4.x (Jackson 3, Security 7, Java API changes) – a major migration deliberately not done here as an unrelated architectural change. The gate will keep blocking until that migration (or a 6.2.x backport) lands; nothing was suppressed. Manual: review the advisories for exploitability, and schedule the Boot 4 upgrade.

## Validation (Java 21, Amazon Linux 2023, Python 3.11)

- Java: 191 tests pass. Angular: 194+ tests pass, production build OK (existing bundle-budget warning unchanged). Python: 4 tests pass; Insights `/ready` OK.
- `integration-tests.sh` (PostgreSQL, Flyway, JWT, STOMP/WebSocket API): 25/25 checks + ledger invariants pass.
- `docker-package.sh`: both images build. `smoke-test.sh` with Kafka, RabbitMQ relay and Insights enabled: 25/25 pass, Kafka outbox relay ready.
- Final scan: see table above (`.ci/reports/security-summary.txt`).

## Manual actions

1. Rotate the Fauxnance API key if `.env` was ever exposed; use Jenkins credentials (`withCredentials`) for any future real secrets.
2. Jenkins agents need Python ≥ 3.10 (`CI_PYTHON_EXE`, e.g. 3.12); Python 3.9 can no longer build Insights. Python 3.11 was installed on this agent via `dnf`.
3. Plan the Spring Boot 4.x upgrade to clear the last 3 findings.

## Build #18 follow-up: "4 critical / 2 moderate" is 3 unique CVEs

Trivy scans `server/pom.xml` and the packaged `team-skeleton.jar`; both report the same three CVEs above, so they were double counted (2 critical ×2, 1 medium ×2 = 6 raw). `ci/scripts/security-report.py` now counts each CVE/package/installed-version once (covered by a unit test). Result: 2 critical, 0 high, 1 moderate. The gate thresholds are unchanged and still block on critical/high.

- Path: `spring-boot-starter-web 3.5.16` → `spring-web`/`spring-webmvc` 6.2.19 (also in `BOOT-INF/lib` of a freshly built JAR; `mvn clean package` regenerates it before the scan).
- Patched: only Spring Framework 7.0.9+ (6.2.x has no fixed release; Maven Central's latest 6.2.x is 6.2.19). Boot 3.5.x does not support Spring 7, so no compatible upgrade exists.
- Applicability (needs manual security review): the code uses no `XsltView`, SSE view fragments, or `Errors.getFieldError(s)()` rendering in views (only `BindingResult.getFieldErrors()` in `GlobalExceptionHandler` for JSON messages). The app serves JSON/REST, so exploitability looks low. Confirm and track the Boot 4 migration; do not suppress.

## Build #19 follow-up: same 3 CVEs, no compatible fix

Archived `java-dependency-audit.json` (Trivy 0.69.3) re-inspected: 3 unique findings, each reported twice (`pom.xml` target and `team-skeleton.jar/BOOT-INF/lib/*.jar` target) – identical package, installed version and fix, so 6 raw / 3 unique.

| CVE | Severity | Package | Installed | Fixed | Path |
|---|---|---|---|---|---|
| CVE-2026-47884 (XsltView SSRF/RCE) | Critical | spring-webmvc | 6.2.19 | 7.0.9 | spring-boot-starter-web 3.5.16 → spring-webmvc |
| CVE-2026-47890 (SSE view-fragment stream corruption) | Critical | spring-webmvc | 6.2.19 | 7.0.9 | spring-boot-starter-web 3.5.16 → spring-webmvc |
| CVE-2026-59281 (XSS via `Errors.getFieldError(s)()` in views) | Medium | spring-web | 6.2.19 | 7.0.9 | spring-boot-starter-web 3.5.16 → spring-web |

- 6.2.19 is the latest 6.2.x on Maven Central; the only fixed release is 7.0.9+ (7.0.11 current). Spring Boot 3.5.x (latest 3.5.16) manages 6.2.x; Boot 4.x manages Spring 7.
- Experiment: overriding `spring-framework.version=7.0.11` on Boot 3.5.16 breaks the test run (e.g. `NoSuchMethodError` on JUnit `ExtensionContext$Store.computeIfAbsent` from spring-test 7, then a hung fork). Not a viable "small" change; no POM change was made.
- Applicability: no `XsltView`, no SSE with view fragments, no view rendering of `Errors` (only `BindingResult.getFieldErrors()` for JSON messages in `GlobalExceptionHandler`); the API is JSON/REST. Exploitability appears low.
- Options for security review: (1) planned Spring Boot 4.x migration (recommended; clears all three); (2) time-boxed, documented risk acceptance citing the non-applicability above; (3) wait for a 6.2.x backport. Scanners and thresholds remain unchanged and nothing is suppressed.
