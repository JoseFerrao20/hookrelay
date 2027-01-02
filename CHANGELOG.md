# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.4.0] - 2027-01-01

API keys in the database. With no configuration change and no database key,
behaviour is the same as 0.3.0.

### Added

- API keys stored in the database (ADR-011): server-generated `hrk_` keys, only a
  SHA-256 hash stored, shown once on creation. Admin API under
  `/api/v1/admin/api-keys` (create, list, read, revoke). Revocation and expiry
  need no restart.
- `HOOKRELAY_SECURITY_API_KEY_CACHE_TTL` (default `10s`, `0` disables).
- Gauge `hookrelay_api_keys{state}`.
- Audit actions `api_key.create` and `api_key.revoke`.
- Startup check: the app refuses to start if a configuration key name or key is
  also in the database.
- Runbook `ApiKeyManagement` and the check (`make api-keys-check`, also run in CI).

### Changed

- `HOOKRELAY_SECURITY_API_KEYS` is optional when
  `HOOKRELAY_SECURITY_ADMIN_API_KEYS` is set. At least one configuration key is
  still required.
- The `key` tag of `hookrelay_api_rate_limited_total` now has one value per key,
  database keys included.

### Upgrade notes

- Migration V6 adds the `api_keys` table.
- Create database keys only after every instance is upgraded; 0.3.0 instances
  reject them.
- Rollback to 0.3.0 is possible: it starts against the V6 schema, database keys
  stop working, configuration keys keep working. Upgrading again brings the
  database keys back.

### Security

- Upgraded to Spring Boot 4.2.1 (Tomcat 11.0.30) to fix CVE-2026-118028
  (CRITICAL, Tomcat RewriteValve). hookrelay does not use the RewriteValve.

## [0.3.0] - 2026-12-16

Encryption key rotation. No API changes for existing endpoints, no schema
migration; with no configuration change, behaviour is the same as 0.2.0.

### Added

- Encryption key rotation (ADR-010): a keyring (`HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEYS`,
  `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_PRIMARY_KEY_ID`) and the `v2:<keyId>:`
  stored format. With no configuration change, values are still written as `v1:`.
- `GET /api/v1/admin/encryption` and `POST /api/v1/admin/encryption/reencrypt`.
- Gauge `hookrelay_encryption_secrets{key_id}`.
- Startup check: the app refuses to start if a stored secret uses a key id that
  is not configured.
- Runbook `EncryptionKeyRotation` and the drill (`make key-rotation-drill`, also
  run in CI).

### Changed

- `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEY` is optional when
  `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEYS` is set.

### Upgrade notes

- Upgrading from 0.2.0 needs no migration and no configuration change.
- Do not start 0.2.0 against a database that holds `v2:` secret values; its
  backfill would encrypt them again and webhook signatures would be wrong. To
  roll back, set the primary key to `v1`, re-encrypt until
  `pendingReencryption` is 0, then deploy 0.2.0.

## [0.2.0] - 2026-12-16

Spring Boot 4 migration. No API, webhook, schema or configuration changes.

### Changed

- Upgraded to Spring Boot 4.2.0 and its library generation (Spring Framework 7,
  Spring Security 7, Hibernate 7, Jackson 3, Tomcat 11, Testcontainers 2,
  springdoc-openapi 3.3.0). Behaviour is unchanged: API, webhooks, database,
  RabbitMQ messages, configuration and metrics stay the same. See ADR-009.
- Upgrading from 0.1.0 needs no migration and can be done as a rolling upgrade:
  0.1.0 and 0.2.0 instances can share the database and the broker.
- `/actuator/health` now lists its JSON fields in alphabetical order and the `ssl`
  component reports `expiringChains` (Spring Boot 4 defaults).

### Fixed

- Validation `errors` entries are always written as `field`, `message`; the key
  order used to change from one application start to the next.

### Security

- Fixed CVE-2026-47884 and CVE-2026-47890 (spring-webmvc) through Spring Framework 7.
- Removed the Tomcat version override; Tomcat is now managed by Spring Boot.
- `.trivyignore` has no accepted vulnerabilities any more.

## [0.1.0] - 2026-12-14

First release.

### Added

- Project foundations: Spring Boot 3 / Java 21 skeleton, Gradle Kotlin DSL build,
  Flyway migrations, Docker Compose stack (PostgreSQL 16, RabbitMQ 3), CI with
  Spotless, tests and a Docker image build, Dependabot and ADRs.
- Endpoint management API: create, list, get, update and soft-delete endpoints
  with per-endpoint event type subscriptions (including the `*` wildcard).
- Event ingestion with transactional fan-out to subscribed endpoints and optional
  `Idempotency-Key` support.
- Delivery pipeline: a PostgreSQL poller with leases and `FOR UPDATE SKIP LOCKED`
  publishes work to RabbitMQ, and workers send the HTTP request with version-based
  claims (at-least-once delivery).
- Retries with exponential backoff and jitter scheduled in PostgreSQL, `DEAD`
  state after the attempt budget is spent or on `410 Gone`, and a RabbitMQ
  dead-letter queue.
- HMAC-SHA256 request signing (`Hookrelay-Signature`) with secret rotation and
  dual signatures during the grace period.
- Observability: Micrometer metrics for Prometheus, structured ECS logs with
  request ids, optional OpenTelemetry tracing, a local Prometheus and Grafana
  stack with dashboards, six alert rules and runbooks.
- Admin and replay: retry and bulk retry of failed deliveries, event replay,
  endpoint recovery, DLQ peek, redrive and purge, and an audit log, all behind a
  separate admin API key role.
- Per-API-key rate limiting (token bucket, `429` with `Retry-After`) and a request
  body size limit (`413`).
- Per-endpoint fairness in dispatch (`hookrelay.dispatch.per-endpoint-batch`).
- Retention job that deletes old finished events, deliveries, attempts, audit
  rows and soft-deleted endpoints in batches, guarded by an advisory lock.
- k6 load test (`make loadtest`) with a report of ingest, attempts, latency and
  backlog.
- Release pipeline: a `vX.Y.Z` tag builds, tests and pushes the image to GHCR
  with provenance and an SBOM, then creates a GitHub Release from this file.
- Deployment guide with a production security checklist, and a rate limiting
  runbook.

### Changed

- The container image is now a slim jlink-based runtime on Alpine.
- Graceful shutdown with a 30 s timeout per phase.
- Webhook `User-Agent` is `hookrelay/0.1.0`, and `/actuator/info` shows the build
  version.

### Security

- API key authentication (bearer) with named keys; `ADMIN` role for admin routes.
- Endpoint secrets are encrypted at rest with AES-256-GCM.
- SSRF protection on endpoint URLs, re-checked at connection time against the
  resolved addresses.
- Health component details are visible to admin keys only.
- CVE scan of the image in CI (Trivy, fixable CRITICAL findings fail the build).
- Tomcat overridden to 10.1.63 to fix five CRITICAL CVEs in the version managed by
  Spring Boot 3.5.16.
- Known and accepted: CVE-2026-47884 and CVE-2026-47890 in `spring-webmvc` 6.2.19 (fixed only
  in Spring Framework 7). The affected features (XsltView, Server-Sent Events with views) are
  not used; see ADR-008. Accepted until 2027-03-31.
