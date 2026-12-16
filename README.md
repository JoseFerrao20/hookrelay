# hookrelay

hookrelay is a reliable webhook delivery service. Producers submit events, and
hookrelay delivers them to subscriber endpoints with retries, exponential backoff,
signing and a dead-letter queue, so receivers never silently miss an event.

Stack: Java 21, Spring Boot 4, PostgreSQL, RabbitMQ. See
[ADR 0001](docs/adr/0001-stack.md).

## Architecture

1. A REST API accepts events and manages endpoints and subscriptions.
2. Events and delivery attempts are stored durably in PostgreSQL.
3. Each delivery is published to RabbitMQ and consumed by delivery workers.
4. Failed deliveries are retried with exponential backoff scheduled in PostgreSQL, then marked `DEAD`; unprocessable messages go to a RabbitMQ dead-letter queue.
5. Outgoing requests are HMAC-signed and checked against SSRF; the API needs a bearer key; metrics and health come from Actuator.

## Run locally

Prerequisites: JDK 21, Docker.

```bash
cp .env.example .env          # optional; defaults match the example values
export HOOKRELAY_API_KEY=dev-only-api-key-change-me-0123456789   # dev only
docker compose up -d          # PostgreSQL (5432) and RabbitMQ (5672, UI on 15672)
./gradlew bootRun             # app on http://localhost:8080 (needs the E4 variables, see Security configuration)
curl http://localhost:8080/actuator/health
```

To run the app in a container as well:

```bash
docker build -t hookrelay:local .
docker compose --profile app up -d
```

Stop the infrastructure with `docker compose down`, and follow logs with
`docker compose logs -f`. `make up`, `make down` and `make logs` are shortcuts.

### Ports

| Service | Port |
|---------|------|
| App (HTTP + Actuator) | 8080 |
| PostgreSQL | 5432 |
| RabbitMQ AMQP | 5672 |
| RabbitMQ management UI | 15672 |

### Configuration

All variables are optional; the defaults work with the local compose stack.

| Variable | Default |
|----------|---------|
| `SERVER_PORT` | `8080` |
| `DB_HOST` / `DB_PORT` | `localhost` / `5432` |
| `DB_NAME` / `DB_USER` / `DB_PASSWORD` | `hookrelay` / `hookrelay` / `hookrelay` |
| `RABBITMQ_HOST` / `RABBITMQ_PORT` | `localhost` / `5672` |
| `RABBITMQ_MANAGEMENT_PORT` | `15672` (compose host port) |
| `RABBITMQ_USER` / `RABBITMQ_PASSWORD` | `hookrelay` / `hookrelay` |
| `RABBITMQ_VHOST` | `/` |

## Authentication

Every API call needs an API key in a bearer header:

```bash
export HOOKRELAY_API_KEY=dev-only-api-key-change-me-0123456789   # dev only
curl -s http://localhost:8080/api/v1/endpoints \
  -H "Authorization: Bearer $HOOKRELAY_API_KEY"
```

A missing or invalid key returns `401` with `WWW-Authenticate: Bearer` and a
Problem Details body. These paths are public: `/actuator/health/**`,
`/actuator/info`, `/v3/api-docs/**`, `/swagger-ui/**` and `/swagger-ui.html`. In
Swagger UI, use "Authorize" and paste the key. Keys are set with
`HOOKRELAY_SECURITY_API_KEYS` (see below). Design notes:
[ADR 0005](docs/adr/0005-security.md).

## API

Base path `/api/v1`, JSON, bearer authentication (see above). Interactive docs: Swagger
UI at <http://localhost:8080/swagger-ui.html> (spec at `/v3/api-docs`). Design
notes: [ADR 0002](docs/adr/0002-data-model-and-api.md).

| Method and path | Purpose |
|-----------------|---------|
| `POST /api/v1/endpoints` | Create an endpoint (secret returned once) |
| `GET /api/v1/endpoints` | List endpoints (`page`, `size`) |
| `GET /api/v1/endpoints/{id}` | Get an endpoint |
| `PATCH /api/v1/endpoints/{id}` | Update an endpoint |
| `DELETE /api/v1/endpoints/{id}` | Soft-delete an endpoint |
| `POST /api/v1/events` | Submit an event (optional `Idempotency-Key` header) |
| `GET /api/v1/events` | List events (`eventType`, `page`, `size`) |
| `GET /api/v1/events/{id}` | Get an event with its deliveries |
| `GET /api/v1/deliveries` | List deliveries (`eventId`, `endpointId`, `status`) |
| `GET /api/v1/deliveries/{id}` | Get a delivery |
| `GET /api/v1/deliveries/{id}/attempts` | List the delivery's attempts |
| `POST /api/v1/endpoints/{id}/secret/rotate` | Rotate the endpoint secret (see Rotating secrets) |

Happy path:

```bash
# 1. Register an endpoint subscribed to order.created
curl -s -X POST http://localhost:8080/api/v1/endpoints \
  -H "Authorization: Bearer $HOOKRELAY_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"url":"https://example.com/webhooks","eventTypes":["order.created"]}'

# 2. Submit an event (202 on first call, 200 on an idempotent replay)
curl -s -X POST http://localhost:8080/api/v1/events \
  -H "Authorization: Bearer $HOOKRELAY_API_KEY" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: order-42' \
  -d '{"eventType":"order.created","payload":{"orderId":42}}'

# 3. List the resulting deliveries (PENDING, then SUCCEEDED, FAILED while a retry is scheduled, or DEAD)
curl -s 'http://localhost:8080/api/v1/deliveries?eventId=<EVENT_ID>' \
  -H "Authorization: Bearer $HOOKRELAY_API_KEY"
```

With the app and infrastructure running, `make smoke` runs the same flow end to
end, including a flaky endpoint that succeeds on attempt 3 and a `410` endpoint that
ends `DEAD` (`scripts/smoke-test.sh`, needs `curl`, `jq` and `openssl`, and a stack running with
fast retries). It also checks the `401` without a key, the signature, the dual
signatures after a rotation and the SSRF rejection. CI runs it on every PR.

Full stack with a local webhook sink (app container plus a receiver on port 8090):

```bash
make up-all     # app + sink, with fast retries (1s initial delay, 5s max, no jitter)
make smoke      # creates an endpoint, sends an event, checks the sink received it
make down-all   # stops everything and removes volumes
```

## How delivery works

PostgreSQL is the source of truth and RabbitMQ distributes the work. Retries
are scheduled in PostgreSQL (`next_attempt_at`) and picked up by the same poller.
Design notes: [ADR 0003](docs/adr/0003-delivery-dispatch.md) and
[ADR 0004](docs/adr/0004-retries-and-dead-letters.md).

```
POST /events ──tx──▶ deliveries (PENDING)
                          │  every poll-interval (PENDING or FAILED, due)
                          ▼
                  DeliveryPoller ── claims due rows (FOR UPDATE SKIP LOCKED),
                          │         sets locked_until, bumps version
                          ▼
            RabbitMQ  exchange hookrelay.deliveries ─▶ queue hookrelay.deliveries.work
                          │   message {deliveryId, version}
                          ▼
                  DeliveryWorker ── claim(id, version) ─▶ HTTP POST ─▶ record result + attempt
```

### Delivery states

```
            ┌──────── retryable failure, attempts left ────────┐
            ▼                                                   │
PENDING ──attempt──▶ SUCCEEDED (terminal)                      │
   │                                                            │
   └──attempt fails──▶ FAILED (next_attempt_at = now + backoff) ┘
                         │
                         └── no attempts left / non-retryable ──▶ DEAD (terminal)
```

`FAILED` means the last attempt failed and a retry is scheduled. `SUCCEEDED` and
`DEAD` are terminal. `DEAD` also covers `410 Gone` (never retried) and
deliveries whose endpoint was deleted or disabled. `lastError` says why, for
example `HTTP 500 (gave up after 10 attempts)`.

### Retry policy

Delay after failed attempt N: `min(max-delay, initial-delay x multiplier^(N-1))`,
randomised by +/- `jitter`. For `429` and `503`, a valid `Retry-After` header
raises the wait (capped at `max-delay`). Properties live under `hookrelay.retry`.

| Property | Env var | Default |
|----------|---------|---------|
| `max-attempts` | `HOOKRELAY_RETRY_MAX_ATTEMPTS` | `10` |
| `initial-delay` | `HOOKRELAY_RETRY_INITIAL_DELAY` | `30s` |
| `multiplier` | `HOOKRELAY_RETRY_MULTIPLIER` | `2.0` |
| `max-delay` | `HOOKRELAY_RETRY_MAX_DELAY` | `6h` |
| `jitter` | `HOOKRELAY_RETRY_JITTER` | `0.2` |

The default schedule is 30s, 1m, 2m, 4m, 8m, 16m, 32m, 64m, 128m (about 4.3 h
in total). `make up-all` and the CI smoke job use fast retries
(`HOOKRELAY_RETRY_INITIAL_DELAY=1s`, `HOOKRELAY_RETRY_MAX_DELAY=5s`,
`HOOKRELAY_RETRY_JITTER=0`) so the smoke test finishes quickly.

### Dead-letter queue

`DEAD` deliveries live only in PostgreSQL. The RabbitMQ DLQ
`hookrelay.deliveries.dlq` (via exchange `hookrelay.deliveries.dlx`) receives
messages the worker could not process: an exception while handling, or a message
that cannot be converted. Nothing consumes it; an admin can peek, redrive or purge it (see
[Admin & replay](#admin--replay)), and the
poller still recovers the delivery row after its lease expires. On startup the
app deletes the old E2 queue `hookrelay.deliveries.dispatch`.

Delivery is at-least-once. Any 2xx response is success. Any other status
(redirects are not followed), an I/O error or a timeout is a failure and is
retried, except `410 Gone`, which is terminal. Every
attempt is recorded and visible at `GET /api/v1/deliveries/{id}/attempts`.

### What receivers get

Each delivery is an HTTP `POST` with the event payload as the JSON body and these
headers:

| Header | Value |
|--------|-------|
| `Content-Type` | `application/json` |
| `User-Agent` | `hookrelay/<app version>` |
| `Hookrelay-Delivery-Id` | Delivery UUID |
| `Hookrelay-Event-Id` | Event UUID |
| `Hookrelay-Event-Type` | Event type |
| `Hookrelay-Attempt` | Attempt number, starting at 1 |
| `Hookrelay-Timestamp` | Send time, Unix epoch seconds |
| `Hookrelay-Signature` | `v1=<signature>` (two entries during a rotation grace period) |
| `Hookrelay-Replay-Of` | Original delivery UUID; sent only on replayed deliveries, not signed |

Dedupe advice: a delivery can occasionally be sent more than once (for example,
when an attempt outlives its lease). Store `Hookrelay-Delivery-Id` and ignore
repeats, and make handlers idempotent. Respond with a 2xx quickly, and do the
heavy work asynchronously.

### Dispatch configuration

Properties live under `hookrelay.dispatch`; each can be set by environment variable.

| Property | Env var | Default |
|----------|---------|---------|
| `enabled` | `HOOKRELAY_DISPATCH_ENABLED` | `true` |
| `poll-interval` | `HOOKRELAY_DISPATCH_POLL_INTERVAL` | `1s` |
| `batch-size` | `HOOKRELAY_DISPATCH_BATCH_SIZE` | `500` |
| `lease` | `HOOKRELAY_DISPATCH_LEASE` | `60s` (must exceed connect + request timeout) |
| `connect-timeout` | `HOOKRELAY_DISPATCH_CONNECT_TIMEOUT` | `5s` |
| `request-timeout` | `HOOKRELAY_DISPATCH_REQUEST_TIMEOUT` | `10s` |
| `consumers` | `HOOKRELAY_DISPATCH_CONSUMERS` | `16` |

With `enabled=false` neither the poller nor the listener runs; the API works as before.

## Admin & replay

Two roles exist. Routes marked **API** accept any key (`$HOOKRELAY_API_KEY`).
Routes marked **Admin** need a key from `HOOKRELAY_SECURITY_ADMIN_API_KEYS`
(`$HOOKRELAY_ADMIN_API_KEY`); without one they answer `403` (`Admin API key
required`), and with no admin keys configured they answer `403` for everyone.
Every state-changing call is recorded in the audit log. Design notes:
[ADR 0007](docs/adr/0007-admin-and-replay.md).

```bash
export HOOKRELAY_API_KEY=dev-only-api-key-change-me-0123456789          # dev only
export HOOKRELAY_ADMIN_API_KEY=dev-only-admin-key-change-me-0123456789  # dev only
```

| Method and path | Role | Purpose |
|-----------------|------|---------|
| `POST /api/v1/deliveries/{id}/retry` | API | Retry one `DEAD` or `FAILED` delivery |
| `POST /api/v1/admin/deliveries/retry` | Admin | Bulk retry by filter |
| `POST /api/v1/events/{id}/replay` | API | Replay an event as new deliveries |
| `POST /api/v1/admin/endpoints/{id}/recover` | Admin | Replay a time range to one endpoint |
| `GET /api/v1/admin/dlq` | Admin | Peek at the DLQ |
| `POST /api/v1/admin/dlq/redrive` | Admin | Move DLQ messages back to the work queue |
| `POST /api/v1/admin/dlq/purge` | Admin | Delete all DLQ messages |
| `GET /api/v1/admin/audit` | Admin | Query the audit log |
| `GET /api/v1/admin/encryption` | Admin | Encryption key status: primary key and stored values per key |
| `POST /api/v1/admin/encryption/reencrypt` | Admin | Re-encrypt stored secrets under the primary key |

### Retry vs replay

A **retry** re-queues an existing delivery that is `DEAD` or `FAILED`. It keeps the
same delivery id, goes to `PENDING` and gets a fresh retry budget; attempt
numbers continue (attempt 11, 12, ...). A delivery that is `PENDING` or
`SUCCEEDED` answers `409`, as does one whose endpoint is deleted or disabled.
A **replay** sends an event again as a **new delivery** with a new id, even if the
event already succeeded; attempts start at 1.

```bash
# Single retry (same delivery id)
curl -s -X POST http://localhost:8080/api/v1/deliveries/<DELIVERY_ID>/retry \
  -H "Authorization: Bearer $HOOKRELAY_API_KEY"
```

### Bulk retry

Always run a dry run first: it only counts. `matched` is every matching row;
`requeued` is limited by `limit` (1 to 10000, default 1000) and skips deleted or
disabled endpoints. Newest deliveries go first. Filters: `endpointId`,
`eventType`, `createdFrom` and `createdTo` (instants, `[from, to)`).

```bash
curl -s -X POST http://localhost:8080/api/v1/admin/deliveries/retry \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"status":"DEAD","endpointId":"<ENDPOINT_ID>","createdFrom":"2026-12-14T08:00:00Z","dryRun":true}'
# {"matched":42,"requeued":0,"dryRun":true}  -- check the count, then repeat with "dryRun":false
```

### Event replay

Targets are the event's current subscribers (enabled, not deleted). Pass
`endpointIds` to narrow them; the body is optional. Endpoints that cannot be used
appear in `skipped` with a reason: `not_found`, `deleted`, `disabled` or
`not_subscribed`.

```bash
curl -s -X POST http://localhost:8080/api/v1/events/<EVENT_ID>/replay \
  -H "Authorization: Bearer $HOOKRELAY_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"endpointIds":["<ENDPOINT_ID>"]}'
```

### Endpoint recovery

After an outage, or to backfill a new endpoint, replay every event in a window
(`events.created_at`, `[from, to)`) to one endpoint. With `onlyFailed` true (the
default), only events whose latest delivery to it is `DEAD`, or that have no
delivery, are sent. The endpoint must exist and be enabled (`404` or `409`
otherwise). Dry run first. Large recoveries are not rate limited before E7, so
keep `limit` modest.

```bash
curl -s -X POST http://localhost:8080/api/v1/admin/endpoints/<ENDPOINT_ID>/recover \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"from":"2026-12-14T08:00:00Z","to":"2026-12-14T10:00:00Z","onlyFailed":true,"limit":1000,"dryRun":true}'
# {"matched":120,"created":0,"dryRun":true}
```

### Dead-letter queue

```bash
# Peek (does not consume; order may change). limit is 1 to 100.
curl -s 'http://localhost:8080/api/v1/admin/dlq?limit=20' \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"

# Redrive: republish messages to the work queue (stale ones are dropped by the version claim)
curl -s -X POST http://localhost:8080/api/v1/admin/dlq/redrive \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY" \
  -H 'Content-Type: application/json' -d '{"limit":100}'

# Purge: delete everything; the confirm string is required, otherwise 400
curl -s -X POST http://localhost:8080/api/v1/admin/dlq/purge \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY" \
  -H 'Content-Type: application/json' -d '{"confirm":"PURGE"}'
```

Peek first and read `deadReason` and `bodyPreview`. Redrive when the cause is
fixed; purge only obsolete messages.

### Audit log

Query newest first, filtered by `action`, `targetType`, `targetId` and `actor`,
with `page` and `size`. Actions: `endpoint.create`, `endpoint.update`,
`endpoint.delete`, `endpoint.secret_rotate`, `delivery.retry`,
`delivery.bulk_retry`, `event.replay`, `endpoint.recover`, `dlq.redrive`,
`dlq.purge`. The actor is the name of the key. Entries never contain keys,
secrets, payloads or full URLs. Event ingestion and reads are not audited.

```bash
curl -s 'http://localhost:8080/api/v1/admin/audit?action=delivery.bulk_retry&actor=ops&size=20' \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"
```

Admin operations are counted by `hookrelay_admin_operations_total{action}`.

### Guidance for receivers

A replayed delivery has a **new** `Hookrelay-Delivery-Id`, so a receiver that
dedupes on it will process the event again. That is intended: someone asked for a
re-send. It also carries `Hookrelay-Replay-Of` (the original delivery id) and the
same `Hookrelay-Event-Id`. If processing twice is harmful, dedupe on the event
id (or your own business key) and treat a delivery with `Hookrelay-Replay-Of` as
a possible repeat. A retried delivery keeps its delivery id, so normal dedupe
still ignores it once it succeeded. `Hookrelay-Replay-Of` is not part of the
signature.

## Verifying webhooks

Every webhook is signed so you can check that hookrelay sent it and that nobody
changed or replayed it. Use the endpoint secret returned when you created it
(`whsec_...`).

Algorithm:

1. Read the headers `Hookrelay-Delivery-Id`, `Hookrelay-Timestamp` and
   `Hookrelay-Signature`, and the **raw request body bytes**, exactly as
   received (do not parse and re-serialize the JSON).
2. Build the signed content: `<deliveryId>.<timestamp>.<body>`, joined with `.`.
3. Compute `HMAC-SHA256` of it. The key is the UTF-8 bytes of the full secret
   string, including the `whsec_` prefix.
4. Encode the result as standard Base64 with padding.
5. `Hookrelay-Signature` is `v1=<sig>`. During a rotation grace period it holds
   two entries separated by a space, `v1=<sigNew> v1=<sigPrevious>`. Accept the
   request if **any** entry matches.
6. Compare in constant time, and reject timestamps more than 5 minutes from your
   clock (replay protection). Optionally dedupe on `Hookrelay-Delivery-Id`.

Python 3 (standard library only):

```python
import base64
import hashlib
import hmac
import time

TOLERANCE_SECONDS = 300  # 5 minutes


def verify(secrets, headers, raw_body, now=None):
    """Return True if the webhook is authentic and fresh.

    secrets   -- full secret strings, including the "whsec_" prefix
                 (pass the old one too while you rotate)
    headers   -- request headers, with lowercase names
    raw_body  -- the request body as bytes, exactly as received
    """
    delivery_id = headers["hookrelay-delivery-id"]
    timestamp = headers["hookrelay-timestamp"]
    header = headers["hookrelay-signature"]

    now = time.time() if now is None else now
    if abs(now - int(timestamp)) > TOLERANCE_SECONDS:
        return False

    signed = f"{delivery_id}.{timestamp}.".encode() + raw_body
    candidates = [part[3:] for part in header.split(" ") if part.startswith("v1=")]
    for secret in secrets:
        digest = hmac.new(secret.encode("utf-8"), signed, hashlib.sha256).digest()
        expected = base64.b64encode(digest).decode("ascii")
        for candidate in candidates:
            if hmac.compare_digest(expected, candidate):
                return True
    return False
```

To check a delivery by hand (for example, from the body and headers recorded by
a test receiver), recompute the signature with `openssl` and look for it in
`Hookrelay-Signature`:

```bash
printf '%s.%s.%s' "$DELIVERY_ID" "$TIMESTAMP" "$BODY" \
  | openssl dgst -sha256 -hmac "$SECRET" -binary | base64
```

## Rotating secrets

```bash
curl -s -X POST http://localhost:8080/api/v1/endpoints/<ENDPOINT_ID>/secret/rotate \
  -H "Authorization: Bearer $HOOKRELAY_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"graceSeconds": 86400}'
```

The body is optional. `graceSeconds` ranges from 0 to 604800 and defaults to
86400 (24 h). The response is `{"secret": "whsec_...", "previousSecretExpiresAt": "<instant>"}`;
the new secret is shown only here. During the grace period each webhook is signed
with both secrets (`v1=<new> v1=<old>`), so you can deploy the new secret to your
receiver without losing events, then drop the old one. With `graceSeconds` of 0
the old secret stops signing at once and `previousSecretExpiresAt` is `null`.
Rotating again during a grace period replaces the previous secret with the one
that was current. An unknown or deleted endpoint returns `404`.

## Security configuration

There are no production defaults for the keys. The local compose stack and
`.env.example` carry dev-only values; never use them in production.

| Property | Env var | Default |
|----------|---------|---------|
| `hookrelay.security.api-keys` | `HOOKRELAY_SECURITY_API_KEYS` (comma-separated; each entry is `<key>` or `<name>:<key>`, key at least 32 characters) | none (required) |
| `hookrelay.security.admin-api-keys` | `HOOKRELAY_SECURITY_ADMIN_API_KEYS` (same format; these keys also get the admin role) | empty (admin routes answer `403`) |
| `hookrelay.security.secret-encryption-key` | `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEY` (Base64 of 32 bytes; the legacy key, id `v1`) | none (optional when `secret-encryption-keys` is set) |
| `hookrelay.security.secret-encryption-keys` | `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEYS` (comma-separated `<id>:<base64 of 32 bytes>`) | empty |
| `hookrelay.security.secret-encryption-primary-key-id` | `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_PRIMARY_KEY_ID` (key that encrypts new values) | `v1` |
| `hookrelay.security.ssrf.allow-private-networks` | `HOOKRELAY_SECURITY_SSRF_ALLOW_PRIVATE_NETWORKS` | `false` |
| `hookrelay.security.ssrf.allowed-hosts` | `HOOKRELAY_SECURITY_SSRF_ALLOWED_HOSTS` (comma-separated) | empty |

The app does not start without an API key or a valid encryption key. Generate
real values with `openssl rand -base64 32` (use a long random string for API
keys). Endpoint secrets are encrypted at rest with AES-256-GCM. The key can be
rotated online; see the
[runbook](docs/runbooks/EncryptionKeyRotation.md) and `make key-rotation-drill`.

Key names match `^[a-z0-9][a-z0-9-]{0,39}$`, for example `ops:<key>`. The name is
the actor in the audit log; keys are never logged. A plain key (no name) is
named `key-<first 8 hex of its sha256>`. Duplicate names, or the same key in both
lists, stop the app at startup. Clients send only the key part in the bearer
header.

### SSRF protection

hookrelay refuses endpoint URLs that target loopback, private, link-local (which
includes the cloud metadata address), CGNAT, multicast or unspecified addresses,
and `localhost` names. The check runs when an endpoint is saved (a `400` on
`url`) and again at connection time on the resolved addresses, which also stops
DNS rebinding. A blocked delivery goes `DEAD` and is not retried. For local
development, list exact hostnames in `HOOKRELAY_SECURITY_SSRF_ALLOWED_HOSTS`
(compose sets `webhook-sink`), or set `HOOKRELAY_SECURITY_SSRF_ALLOW_PRIVATE_NETWORKS=true`
on a machine nobody else can reach. Never do either in production.

## Observability

### Metrics

hookrelay exposes Prometheus metrics at `/actuator/prometheus`. The endpoint
requires the API key. Every series carries `application="hookrelay"`. The full
catalogue is in [ADR 0006](docs/adr/0006-observability.md) and
[`docs/contracts/E5.md`](docs/contracts/E5.md).

```bash
curl -H "Authorization: Bearer $HOOKRELAY_API_KEY" http://localhost:8080/actuator/prometheus
```

The gauge `hookrelay_encryption_secrets{key_id}` counts stored secret values per
encryption key id.

Prometheus uses the same bearer credentials in its scrape config.

### Logs

In containers, logs are ECS JSON (`LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`, the
compose default). Outside containers they stay human-readable. Send
`X-Request-Id` (1 to 64 characters of `A-Za-z0-9._-`) to choose the request id;
otherwise a UUID is generated. It is echoed in the response header and logged as
`requestId`. While the worker handles a message, logs also carry `deliveryId`,
`eventId`, `endpointId` and `attempt`.

### Tracing

Tracing is off by default. Enable it with `HOOKRELAY_TRACING_ENABLED=true`, and
set `MANAGEMENT_OTLP_TRACING_ENDPOINT` to an OTLP HTTP endpoint (for example
`http://jaeger:4318/v1/traces`). Sampling is set by
`HOOKRELAY_TRACING_SAMPLING_PROBABILITY` (default `1.0`). Traces follow a
delivery from poller publish to worker consume to the webhook send. Trace
headers are never sent to receivers.

### Local stack

```bash
make up-obs
```

| Service | URL |
|---------|-----|
| Grafana (dashboard `hookrelay — Overview`) | http://localhost:3000 |
| Prometheus | http://localhost:9090 |
| Jaeger | http://localhost:16686 |

Grafana allows anonymous viewing, and the admin login is `admin`/`admin`. These
are development defaults only. Stop everything with `make down-obs`.

### Alerts and runbooks

Alert rules are in
[`observability/prometheus/alerts.yml`](observability/prometheus/alerts.yml),
validated in CI with `promtool`. Each alert links to a runbook:

- [HookrelayDown](docs/runbooks/HookrelayDown.md)
- [HookrelayDeliveryLag](docs/runbooks/HookrelayDeliveryLag.md)
- [HookrelayDeadDeliveries](docs/runbooks/HookrelayDeadDeliveries.md)
- [HookrelayDlqNotEmpty](docs/runbooks/HookrelayDlqNotEmpty.md)
- [HookrelayHighFailureRate](docs/runbooks/HookrelayHighFailureRate.md)
- [HookrelayPollerFailing](docs/runbooks/HookrelayPollerFailing.md)

## Development

| Purpose | Command |
|---------|---------|
| Build + tests + lint | `./gradlew build` |
| Lint only | `./gradlew spotlessCheck` |
| Auto-format | `./gradlew spotlessApply` |

Tests use Testcontainers and need a running Docker daemon. CI runs on every
pull request and push to `main`. Commits follow
[Conventional Commits](https://www.conventionalcommits.org/).

## Limits

| Limit | Property / env var | Default |
|-------|--------------------|---------|
| API rate per key (tokens per second) | `hookrelay.limits.api.rate` / `HOOKRELAY_LIMITS_API_RATE` | `100` |
| Burst (bucket size) | `hookrelay.limits.api.burst` / `HOOKRELAY_LIMITS_API_BURST` | `200` |
| Rate limit on/off | `hookrelay.limits.api.enabled` / `HOOKRELAY_LIMITS_API_ENABLED` | `true` |
| Max request body | `hookrelay.limits.max-body-bytes` / `HOOKRELAY_LIMITS_MAX_BODY_BYTES` | `262144` (256 KiB) |
| Deliveries leased per endpoint per poll | `hookrelay.dispatch.per-endpoint-batch` / `HOOKRELAY_DISPATCH_PER_ENDPOINT_BATCH` | `100` |

Authenticated `/api/v1/**` calls are limited per API key name with an in-memory
token bucket. Over the limit the API answers `429` with `Retry-After`; a body
over the size limit gets `413`. The rate limit is **per instance**, so several
instances multiply it. The per-endpoint batch keeps one busy endpoint from
starving the others (effectively that many sends per poll interval per
endpoint, per instance). See the
[RateLimiting runbook](docs/runbooks/RateLimiting.md) and
[ADR 0008](docs/adr/0008-hardening-and-release.md).

## Retention

A background job deletes old data in batches, one instance at a time:

| Data | Property / env var | Default |
|------|--------------------|---------|
| Finished events with their deliveries and attempts | `hookrelay.retention.events` / `HOOKRELAY_RETENTION_EVENTS` | `30d` |
| Audit rows | `hookrelay.retention.audit` / `HOOKRELAY_RETENTION_AUDIT` | `365d` |
| Job on/off | `hookrelay.retention.enabled` / `HOOKRELAY_RETENTION_ENABLED` | `true` |

Events with a delivery still `PENDING` or `FAILED` are kept. Soft-deleted
endpoints are purged once nothing references them. The idempotency window equals
the events retention: after an event is deleted, its `Idempotency-Key` can be
reused. Metric: `hookrelay_retention_deleted_total{type}`.

## Deployment

See the [deployment guide](docs/operations/deployment.md), including the
production security checklist. Images are published to GHCR:

```bash
docker pull ghcr.io/joseferrao20/hookrelay:0.2.0
```

## Releases

Versions follow [SemVer](https://semver.org/) (0.x until the API is stable).
To cut a release:

1. Set `version = "X.Y.Z"` in `build.gradle.kts`.
2. Move the `[Unreleased]` entries in `CHANGELOG.md` to a `## [X.Y.Z] - <date>` section.
3. Merge to `main`, then tag and push: `git tag vX.Y.Z && git push origin vX.Y.Z`.

The release workflow checks the tag against `build.gradle.kts`, builds and tests,
pushes `ghcr.io/joseferrao20/hookrelay:X.Y.Z` and `:latest` (with provenance and
an SBOM), and creates a GitHub Release from the CHANGELOG section.

## Roadmap

| Milestone | Scope | Status |
|-----------|-------|--------|
| E0 | Foundations: project skeleton, local infrastructure, CI, docs | done |
| E1 | Endpoints and data model | done |
| E2 | Delivery pipeline | done |
| E3 | Retries, backoff and DLQ | done |
| E4 | Signing and security | done |
| E5 | Observability | done |
| E6 | Admin and replay | done |
| E7 | Hardening and release | done |
| E8 | Spring Boot 4 migration | done |
| E9 | Encryption key rotation | current |

## Future work

- Multi-tenancy and a UI.
- API keys managed in the database instead of configuration.
- A shared (cluster-wide) rate limiter.
- Helm chart or Kubernetes manifests.
