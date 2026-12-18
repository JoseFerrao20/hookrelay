# Deployment guide

How to run hookrelay in production. For local development see the
[README](../../README.md).

## Image

```bash
docker pull ghcr.io/joseferrao20/hookrelay:0.3.0
```

Pin a version in production; `latest` moves. The image runs as user 10001,
listens on 8080 and has a `wget` healthcheck on `/actuator/health`.

## Prerequisites

- PostgreSQL 16. Flyway creates and migrates the schema on startup.
- RabbitMQ 3 with a dedicated vhost and user.
- A TLS-terminating reverse proxy or load balancer in front of the app.

## Required configuration

| Variable | Notes |
|----------|-------|
| `HOOKRELAY_SECURITY_API_KEYS` | `name:key,name:key`; each key at least 32 characters; optional when the admin list is set |
| `HOOKRELAY_SECURITY_ADMIN_API_KEYS` | admin keys, same format; separate from the API keys |
| `HOOKRELAY_SECURITY_API_KEY_CACHE_TTL` | how long an instance caches a database key lookup (default `10s`; `0` disables the cache) |
| `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEY` | Base64 of 32 random bytes; the legacy key (id `v1`), optional when the next variable is set |
| `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEYS` | `id:base64,id:base64`; extra encryption keys for rotation (default empty) |
| `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_PRIMARY_KEY_ID` | id of the key that encrypts new values (default `v1`) |
| `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD` | PostgreSQL |
| `RABBITMQ_HOST`, `RABBITMQ_PORT`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD`, `RABBITMQ_VHOST` | RabbitMQ |

Generate values:

```bash
openssl rand -base64 32                       # encryption key
openssl rand -base64 48 | tr -d '\n'; echo    # an API key (64 characters)
```

Keep them in a secret manager, not in git or image layers. The app refuses to
start without an API key or a valid encryption key. Losing the encryption key
makes stored endpoint secrets unreadable, so back it up separately from the
database.

## Running several instances

Instances share nothing but PostgreSQL and RabbitMQ and are safe to scale out:

- The poller leases rows with `FOR UPDATE SKIP LOCKED`; two instances never
  lease the same delivery, and workers claim by version.
- The retention job takes an advisory lock; one instance cleans at a time.
- **Rate limits and fairness are per instance.** With N instances, multiply the
  effective API rate and the per-endpoint send rate by N.
- Delivery is at least once; receivers must dedupe on `Hookrelay-Delivery-Id`.

## Sizing knobs

| Setting | Env var | Default |
|---------|---------|---------|
| Worker consumers | `HOOKRELAY_DISPATCH_CONSUMERS` | `16` |
| Poll batch | `HOOKRELAY_DISPATCH_BATCH_SIZE` | `500` |
| Per-endpoint batch | `HOOKRELAY_DISPATCH_PER_ENDPOINT_BATCH` | `100` |
| Poll interval | `HOOKRELAY_DISPATCH_POLL_INTERVAL` | `1s` |
| API rate / burst | `HOOKRELAY_LIMITS_API_RATE` / `_BURST` | `100` / `200` |
| Max body | `HOOKRELAY_LIMITS_MAX_BODY_BYTES` | `262144` |
| Retention of events | `HOOKRELAY_RETENTION_EVENTS` | `30d` |
| Retention of audit rows | `HOOKRELAY_RETENTION_AUDIT` | `365d` |

Keep the database pool at least as large as consumers plus a few connections
for the poller and API. Use `make loadtest` against a staging copy to find your
ceiling; the baseline is recorded in the release PR.

Retention also defines the idempotency window: after an event is deleted its
`Idempotency-Key` can be reused.

## Upgrades

- Flyway migrations are forward-only. Back up before upgrading, and do not roll
  back to an older image after a migration ran unless the release notes say it
  is compatible.
- Roll instances one at a time. On `SIGTERM` the app drains in-flight requests
  and messages for up to 30 s (`server.shutdown: graceful`), so set the
  orchestrator's stop timeout above that. Leases from an interrupted attempt
  expire and the poller retries them.
- Read the CHANGELOG before upgrading.

## Backups

- PostgreSQL is the source of truth: take regular base backups plus WAL
  archiving, and test restores. RabbitMQ holds only hints; after a restore the
  poller republishes due deliveries.
- Back up the encryption key and the API keys in your secret manager.

## Observability

- Prometheus scrapes `/actuator/prometheus` with a bearer API key
  (`authorization` in the scrape config). Example config:
  `observability/prometheus/prometheus.yml`.
- Load `observability/prometheus/alerts.yml`. Each alert links to a runbook in
  [`docs/runbooks`](../runbooks), including [RateLimiting](../runbooks/RateLimiting.md).
- Health: anonymous callers get only the status (use it for probes). Admin keys
  see component details. `/actuator/info` shows the version.
- Logs are structured ECS JSON in containers and carry `X-Request-Id`.

## Production security checklist

- [ ] No dev-only values: none of the keys or the encryption key from
      `.env.example` or `docker-compose.yml`, and no `dev-only` strings.
- [ ] Unique API keys per producer; admin keys separate and held by few people.
- [ ] Encryption key generated with `openssl rand -base64 32` and stored in a
      secret manager.
- [ ] TLS terminated in front of the app; port 8080 is not exposed publicly.
- [ ] `/actuator/**` (especially `/actuator/prometheus`), Swagger UI and
      `/v3/api-docs` restricted at the proxy to internal networks, or disabled.
- [ ] SSRF: `HOOKRELAY_SECURITY_SSRF_ALLOW_PRIVATE_NETWORKS` unset or `false`
      and `HOOKRELAY_SECURITY_SSRF_ALLOWED_HOSTS` empty. Egress from the app
      limited to what receivers need.
- [ ] PostgreSQL and RabbitMQ not reachable from the internet; strong,
      dedicated credentials; TLS to them where the network is not private.
- [ ] Container runs as the non-root user with a read-only root filesystem where
      possible.
- [ ] Image pinned to a version; CI image scan is green.
- [ ] Key rotation plan: API keys are created, rotated and revoked at runtime;
      see the [ApiKeyManagement runbook](../runbooks/ApiKeyManagement.md). Keep one
      configuration admin key as break-glass access. The encryption
      key rotates online: see the
      [EncryptionKeyRotation runbook](../runbooks/EncryptionKeyRotation.md). Endpoint secrets rotate with
      `POST /api/v1/endpoints/{id}/secret/rotate`.
- [ ] Rate limit, body limit and retention reviewed for your traffic.
- [ ] Backups taken and a restore tested.
- [ ] Upgrading from 0.2.0: read the rollback note in the
      [EncryptionKeyRotation runbook](../runbooks/EncryptionKeyRotation.md). 0.2.0 must
      not start against a database that holds `v2:` secret values.
- [ ] Upgrading to the version with database API keys: migration V6 adds the
      `api_keys` table. Create database keys only after every instance runs this
      version; 0.3.0 instances reject them. Rolling back to 0.3.0 is possible:
      database keys stop working, configuration keys keep working.
- [ ] Alerts routed to an on-call channel.
