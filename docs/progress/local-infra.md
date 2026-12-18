# local-infra

Branch: e0/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| compose + .env.example | done | see git log | - |
| Dockerfile + .dockerignore | done (not built, see Problems) | see git log | coordinator builds at integration |
| Makefile | done | see git log | - |
| verification | done | see git log | - |

## Decisions
- Compose project `name: hookrelay` set at top level so default project name is stable.
- `make up` uses `docker compose up -d --wait` so it returns once services are healthy.
- Dockerfile uses Spring Boot layered extraction (`-Djarmode=tools extract --layers`); runs `java -jar hookrelay.jar` from the extracted dir. Tests are skipped in the image build (`-x test`) since CI runs them.
- Dockerfile dependency-cache layer runs `./gradlew dependencies` (failure tolerated) before copying `src`.
- Container runtime user UID/GID 10001; JVM flags via `JAVA_TOOL_OPTIONS` (MaxRAMPercentage=75, ExitOnOutOfMemoryError).
- App healthcheck uses `wget` (busybox, present in alpine) against `/actuator/health` on `$SERVER_PORT`.
- Inside compose, app gets `DB_HOST=postgres`, `RABBITMQ_HOST=rabbitmq` and the in-network ports 5432/5672.

## Problems
- Docker Hub returned 429 on first pulls; resolved by retrying later.
- Dockerfile not built: app source and Gradle wrapper are not on this branch and no system Gradle is available to make a throwaway wrapper project; coordinator verifies at integration.
- `docker compose config` valid; `up -d --wait` brought postgres and rabbitmq to healthy (tested with project `hookrelay-infra-test`, removed with `down -v`).

## E1

Branch: e1/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| scripts/smoke-test.sh | done (validated vs mock server) | see git log | coordinator runs it against the real app at integration |
| Makefile run/smoke/build/format | done | see git log | - |

### Decisions
- Delivery checks filter by the created endpoint's id, so other endpoints subscribed to `smoke.test` do not break the "exactly one delivery" assertion.
- Missing curl/jq exits 2; any failed step exits 1 and prints "SMOKE TEST FAILED at step: <n>". The script best-effort deletes its endpoint on failure.
- Compose/Dockerfile unchanged (contract does not require changes).

### Problems
- shellcheck not available; checked with `bash -n` and a throwaway Python mock server (pass, replay mismatch, bad delete status) kept outside the repo.

## E2

Branch: e2/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| scripts/webhook-sink.py | done | see git log | - |
| compose `webhook-sink` (profile `sink`), SINK_PORT | done | see git log | - |
| smoke-test.sh new steps 6-8 | done (validated vs mock API) | see git log | coordinator runs against real app at integration |
| Makefile up-all/down-all | done | see git log | - |

### Decisions
- Sink records header names as received; the smoke test matches `Hookrelay-Delivery-Id` case-insensitively and compares the body as parsed JSON.
- `make clean` now also includes the `sink` profile.
- Sink healthcheck uses busybox `wget` on `/received`.

### Problems
- Real dispatch not on this branch; smoke steps validated against a throwaway mock API (outside the repo). Sink verified alone and as a compose service (project `hookrelay-e2-infra`, removed with `down -v`).

## E3

Branch: e3/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| sink `/status/<code>` and `/flaky/<key>?fail=<n>` | done (curl-verified) | see git log | - |
| compose retry env vars + `.env.example` | done (`docker compose config` ok) | see git log | - |
| Makefile `up-all` fast retries | done | see git log | - |
| smoke-test.sh steps 9-11 (flaky, 410, cleanup + hint) | done (validated vs mock API) | see git log | coordinator runs against real app at integration |

### Decisions
- Original delete step is now step 11 and also deletes the flaky and 410 endpoints; failure cleanup removes them too.
- Sink: unknown/invalid `/status/<x>` or non-numeric `fail` falls back to 200 / fail=0.

### Problems
- Retry code is not on this branch; smoke steps 9-10 validated against a throwaway mock API (outside the repo). Sink verified as a compose service (project `hookrelay-e3-infra`, removed with `down -v`).

## E4

Branch: e4/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| compose `app` security env (dev-only defaults) + `.env.example` | done (`docker compose config` ok) | see git log | - |
| sink records `body_b64` (exact raw bytes) | done | see git log | - |
| smoke-test.sh: Bearer key, 401, signature, rotation, SSRF, openssl required | done (validated vs mock API) | see git log | coordinator runs against real app at integration |

### Decisions
- Dev encryption key generated once with `openssl rand -base64 32` and hardcoded as the compose default and in `.env.example`.
- Sink keeps `body` (lossy UTF-8) and adds `body_b64`; the smoke test signs over the decoded `body_b64` bytes.
- Smoke steps renumbered 1-15 (401 = 2, signature = 10, rotation = 11, SSRF = 14).
- The rotation step posts a second `smoke.test` event, so it uses the main endpoint with default grace.

### Problems
- App E4 code not on this branch; the full flow passed against a throwaway mock API (outside the repo) that signs in Python, so openssl was checked against an independent HMAC implementation.

## E5

Branch: e5/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| compose `observability` profile (prometheus v3.17.0, grafana 13.3.3, jaeger 2.23.0) + app env vars + `.env.example` | done (config ok; stack brought up, healthy) | see git log | - |
| `prometheus.yml`, Grafana provisioning, 11-panel dashboard | done (promtool ok; Grafana API shows datasource uid `prometheus` and the dashboard) | see git log | - |
| Makefile `up-obs`/`down-obs` (`clean` also drops the profile) | done | see git log | - |
| smoke-test.sh steps 15-16 (prometheus 401/200 + series, X-Request-Id echo); cleanup is now step 17 | done (validated vs mock) | see git log | coordinator runs against real app |
| `scripts/obs-check.sh` | done (Grafana/rules checks verified; target and Jaeger-service checks need the app) | see git log | coordinator runs after `make up-obs && make smoke` |

### Decisions
- Jaeger 2.23.0 no longer serves `/api/services` (404); `obs-check.sh` uses `/api/v3/services` (`.services`).
- Jaeger OTLP HTTP 4318 is `expose`d only (verified reachable on the compose network); no healthcheck on jaeger (image has no shell tools).
- Dashboard JSON is generated with `schemaVersion` 39; Grafana provisions it from `/var/lib/grafana/dashboards`.
- `prometheus.yml` carries the dev API key inline with a `# DEV ONLY` comment.

### Problems
- `alerts.yml` is owned by ci-docs; until merged, the prometheus bind mount points to a missing file. Verified with a placeholder alerts file outside the repo via a temporary override.
- App metrics not on this branch: dashboards and series checks not exercised against real series.

## E6

Branch: e6/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| `webhook-sink.py` `/control/<key>` + `/switch/<key>` | done (verified directly) | see git log | - |
| compose + `.env.example`: named dev key `dev:`, `HOOKRELAY_SECURITY_ADMIN_API_KEYS` (`admin:`), `HOOKRELAY_ADMIN_API_KEY` | done (compose config ok, all profiles) | see git log | - |
| smoke-test.sh steps 17-19 (retry, replay, admin/audit/dlq); cleanup is now step 20 | done (steps 17-19 validated vs a throwaway mock API) | see git log | coordinator runs `make up-all && make smoke` against the real app |

### Decisions
- `prometheus.yml` unchanged: the bearer is the key part, which stays the same.
- Control POSTs are not recorded in `/received`; invalid bodies answer 400.

### Problems
- E6 API not on this branch: new smoke steps only exercised against a mock.

## E7

Branch: e7/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Slim jlink `Dockerfile` (jdk-alpine build, `alpine:3.24.4` runtime, uid 10001, OCI labels, `ARG VERSION=0.1.0`) | done (jlink/runtime stages validated with a host-built jar; full smoke steps 1-19 pass on it) | see git log | CI validates the in-container Gradle build |
| `loadtest/ingest.js`, `loadtest/report.sh`, `make loadtest`, compose `k6` service (profile `loadtest`) | done (RATE=20 DURATION=20s run against the E6 stack: thresholds met, report printed) | see git log | coordinator records the baseline (default RATE=50, 60s) on E7 code |
| compose + `.env.example` E7 variables | done (compose config ok) | see git log | - |
| smoke steps 20-21 (413, anonymous health/info); cleanup is now step 22 | done (validated vs a throwaway mock; fail on E6 as expected) | see git log | coordinator runs `make up-all && make smoke` on E7 code |

### Image size (hookrelay:local)
- Before (eclipse-temurin:21-jre-alpine, E6 app): layers ~272 MB (165 MB dependencies + 44 MB base-less JRE layer + 62.7 MB JRE), `docker images` DISK USAGE 414-430 MB, content (compressed) 133-142 MB.
- After (jlink 26 modules on alpine:3.24.4): layers ~149 MB (JRE 64 MB, app layers 75.6 MB, alpine 9 MB), `docker images` DISK USAGE 261 MB (containerd unpacked accounting), content 112 MB. The ≤ 200 MB target holds by layer size.

### Decisions
- jdeps runs on the extracted application jar with `--class-path` over the extracted dependency jars; extra modules: `jdk.crypto.ec, jdk.unsupported, java.instrument, jdk.management, jdk.naming.dns, java.net.http` (contract) plus `java.management.rmi, java.security.jgss, java.sql.rowset, jdk.zipfs`. `jdk.localedata` omitted (not needed). The resulting runtime has 26 modules.
- `make loadtest` recreates the app with `HOOKRELAY_LIMITS_API_RATE=100000`/`BURST=200000` (override with `LOADTEST_API_RATE`/`LOADTEST_API_BURST`); the raised limits persist until the app is next recreated (`make up-all`). k6 runs as a compose service in the `loadtest` profile, so it joins the project network automatically.
- `report.sh` waits up to `DRAIN_SECONDS` (60) for the backlog to drain; latency percentiles are linear estimates from the histogram buckets (coarse: first bucket is 1 s).
- `webhook-sink.py` now keeps only the latest `MAX_RECORDS` (20000) requests so load tests cannot exhaust memory.

### Problems
- In-container Gradle fails here (TLS interception of Maven Central), so the build stage was validated with a temporary Dockerfile + context outside the repo that copies a host-built `hookrelay.jar` and is otherwise identical.
- k6 teardown deletes endpoints right after the run, so deliveries still queued are completed as `dead`/skipped (reflected in the report on the E6 run); the latency numbers are therefore best read from a run long enough to drain, or by raising DURATION.

## E8

Branch: e8/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Review Dockerfile jlink module list for Boot 4 | done (no change needed on paper; jdeps + EXTRA unchanged) | see git log | confirm on a real Boot 4 image in integration |
| `scripts/image-check.sh` + `make image-check` | done (shellcheck clean) | see git log | - |
| Verify on Boot 3 main image | done: 148 MB, 26 modules, readiness UP in 24 s; size-limit and timeout failure paths verified, container always removed | see git log | - |
| Verify on Boot 4 (e8/app-skeleton) | todo | - | origin/e8/app-skeleton is not pushed yet: verify against Boot 4 in integration (`make up && docker compose build app && make image-check`, then diff `java --list-modules` against the Boot 3 list below) |

### Decisions
- Dockerfile unchanged: Tomcat 11 and Jackson 3 are pure classpath dependencies that jdeps scans; the EXTRA list (crypto.ec, unsupported, instrument, management, naming.dns, net.http, management.rmi, security.jgss, sql.rowset, zipfs) already covers TLS, DNS, JMX and reflection needs and nothing is removed. The pre-fetch step (`./gradlew dependencies`, failure tolerated) is plugin-agnostic.
- Size is the sum of uncompressed layer sizes from `docker history --human=false`; `docker image inspect .Size` reports 261 MB here because of containerd snapshotter accounting and would give false failures.
- The check container joins the compose network (`hookrelay_default`), reaches `postgres`/`rabbitmq` by name, and publishes readiness on 127.0.0.1:${HOST_PORT:-18080} (not 8080, to avoid clashing with `make run`).
- Boot 3 baseline modules (26): java.base, java.compiler, java.datatransfer, java.desktop, java.instrument, java.logging, java.management.rmi, java.management, java.naming, java.net.http, java.prefs, java.rmi, java.scripting, java.security.jgss, java.security.sasl, java.sql.rowset, java.sql, java.transaction.xa, java.xml, jdk.crypto.ec, jdk.jfr, jdk.management, jdk.naming.dns, jdk.net, jdk.unsupported, jdk.zipfs.

### Problems
- shellcheck was not installed; installed with `pip install shellcheck-py`. The only finding (SC2329 for a trap-invoked function) is silenced with a directive.
- A stale rabbitmq volume made it exit with an .erlang.cookie eacces error; `docker compose down -v` fixed it (environmental).
- origin/e8/app-skeleton does not exist yet, so no Boot 4 image size or module diff is recorded.

## E9

Branch: e9/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| compose + `.env.example` vars | done | see git log | - |
| `scripts/key-rotation-drill.sh`, `make key-rotation-drill`, `make help` | done (shellcheck clean) | see git log | - |
| Run the drill against the app branch | todo | - | verify against the app branch in integration |

### Decisions
- Helpers are duplicated in the drill, not factored out of `smoke-test.sh`, so `make smoke` is untouched.
- Retiring the legacy key uses a temporary compose override with `!reset null` (an empty value would fall back to the dev default, since the compose default uses `:-`).
- The trap rolls everything back to the legacy key (both keys, primary v1, re-encrypt, delete drill endpoints) before restoring the default config, otherwise the default app would refuse to start on `drill-2` values.
- The drill sets the fast-retry variables like `make up-all` so restarts keep the dev stack's settings.
- `make help` did not exist; added a short one that lists the new target.

### Verification (E9)
- shellcheck clean; `docker compose config` valid; the `!reset null` override removes the legacy key and passes the new variables (checked with `docker compose config`).
- origin/e9/app-skeleton had no app code yet (same commit as main), so the drill was not run end to end: verify against the app branch in integration (`make up-all && make smoke && make key-rotation-drill`, twice).

## E10

Branch: e10/local-infra

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| compose + `.env.example` (`HOOKRELAY_SECURITY_API_KEY_CACHE_TTL`) | done | see git log | - |
| `scripts/api-keys-check.sh`, `make api-keys-check`, `make help` | done (shellcheck clean) | see git log | - |
| Run the check against the app branch | todo | - | verify against the app branch in integration (`make up-all && make smoke && make api-keys-check` twice, then `make key-rotation-drill`) |

### Decisions
- Helpers are not factored into `scripts/lib`: `smoke-test.sh` and the drill are untouched, so they behave identically.
- Names are `check-<epoch>-<4 hex>-a|m|x` (at most 28 characters).
- Every output line goes through a filter that masks `hrk_...` values, including failure bodies.
- Audit step filters by `action` and `targetId`, so it does not depend on paging; it asserts exactly one `api_key.revoke` row for the API key after the double revoke.
- The metric is polled for up to 40s because `MetricsSampler` runs on an interval; skipped with a note if `/actuator/prometheus` is not HTTP 200.
- The ADMIN key is revoked by the configuration admin key in step 9 and must then get 401. The cleanup trap also revokes all three keys and deletes the endpoint on failure.
- `image-check.sh` is unchanged (it does not need the new variable).
