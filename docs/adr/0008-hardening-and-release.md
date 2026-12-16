# 0008. Hardening and release

## Status

Accepted

## Date

2026-12-14

## Context

Before 0.1.0 hookrelay must survive misuse and noisy neighbours, keep its
database bounded, run in a small image, and ship through a repeatable pipeline.
The service is single-tenant and has no shared cache beyond PostgreSQL and
RabbitMQ.

## Decision

**Rate limit per API key, in memory.** A token bucket per API key name
(`rate` 100/s, `burst` 200) answers `429` with `Retry-After`. It is per
instance, so with N instances the effective limit is up to N times the
configured rate, and a restart resets the buckets. This is accepted: the limit
protects the service from a runaway client, it is not a billing quota. A
shared limiter (Redis, PostgreSQL) would add a dependency and a hot path;
it can come later. Actuator and unauthenticated calls are not limited.

**Body limit.** `hookrelay.limits.max-body-bytes` (256 KiB) is enforced by
counting bytes actually read, so chunked requests are covered, and by an early
check of `Content-Length`. The answer is `413`.

**Fairness through a windowed lease.** The poller ranks due deliveries per
endpoint with `ROW_NUMBER() OVER (PARTITION BY endpoint_id ...)` and leases at
most `per-endpoint-batch` (100) per endpoint per poll. PostgreSQL forbids
`FOR UPDATE` with window functions, so the ranking is an unlocked inner query
and the lock is taken by an outer `SELECT ... WHERE id IN (...) FOR UPDATE SKIP
LOCKED` that repeats the due conditions. This gives each endpoint an effective
rate of `per-endpoint-batch` sends per poll interval per instance, so one busy
or bulk-retried endpoint cannot starve the rest or flood a receiver.

Defaults come from the E7 load test (`make loadtest`, 50 events/s × 5 endpoints = 250 deliveries/s): `consumers 16`, `batch-size 500`, `per-endpoint-batch 100`, with the webhook connection pool sized to `consumers` (Apache's default of 5 connections per route capped a single receiver host at 5 parallel sends). Baseline on one instance: 250 deliveries/s sustained, delivery latency p50 0.95 s / p95 1.7 s (bounded by the 1 s poll interval), API p95 31 ms, 0 failed requests, 0 dead deliveries.

**Retention.** `RetentionJob` deletes in batches, taking
`pg_try_advisory_xact_lock` in each transaction so only one instance cleans at
a time. Events older than 30 days (with no `PENDING` or `FAILED` delivery),
audit rows older than 365 days and orphaned soft-deleted endpoints are
removed. Consequence: **the idempotency window equals the events retention**;
once an event is deleted its `Idempotency-Key` can be reused.

**Health details.** `show-details: when-authorized` with the `ADMIN` role.
Probes and compose healthchecks see only the status; component details (which
can reveal infrastructure) need an admin key.

**jlink instead of distroless.** The image uses a custom JRE (jdeps plus
explicitly added modules, `jlink --strip-debug --compress=zip-6`) on a pinned
Alpine base. Distroless Java images are larger than a jlink runtime and carry
a full JRE; a jlink image is smaller and keeps `wget` for the healthcheck. The
cost is maintaining the module list: a missing module fails at runtime, which
the smoke test catches.

**Release flow and versioning.** SemVer, staying on `0.x` until the API is
stable (minor versions may break). A release is: bump `version` in
`build.gradle.kts`, move the CHANGELOG entries to a dated section, push the tag
`vX.Y.Z`. The workflow fails if the tag and `build.gradle.kts` differ, builds
and tests, pushes `ghcr.io/joseferrao20/hookrelay:<version>` and `:latest`
with provenance and an SBOM, and creates a GitHub Release from the matching
CHANGELOG section.

**CVE scanning policy.** CI scans the built image with Trivy and fails on
fixable `CRITICAL` findings (`ignore-unfixed`). Lower severities are reported
in the table artifact but do not block. Dependabot keeps Gradle, Actions and
Docker dependencies current, which is the normal fix path.

## Alternatives

- **Shared (Redis/PostgreSQL) rate limiter:** exact global limits, but a new
  dependency or a write per request. Deferred.
- **Rate limit at a reverse proxy only:** good for IP-level limits, but it
  cannot see API key names. Both can be used together.
- **Per-endpoint queues in RabbitMQ:** stronger isolation, much more
  topology. The windowed lease is one query.
- **Distroless or Temurin JRE image:** simpler to build, larger.
- **Scheduled retention via database partitions:** efficient drops, but heavy
  schema work for 0.1.0.
- **Fail CI on HIGH CVEs:** noisy; unfixed or base-image findings would block
  unrelated work.

## Consequences

- Operators must multiply the rate limit and fairness numbers by the instance
  count, and document it for clients.
- Old data disappears by design; anyone needing longer history must raise the
  retention or export first.
- The jlink module list is part of the image's maintenance.
- Pushing the `v0.1.0` tag is a deliberate human step after merge.

## Addendum: first image scan (2026-12-14)

The first `image-scan` run on the 0.1.0 image found CRITICAL CVEs in two libraries.

- **Tomcat** (`tomcat-embed-core` 10.1.55, managed by Spring Boot 3.5.16): five CVEs with
  fixes in later 10.1.x patches. They are **fixed** by overriding `tomcat.version` to
  10.1.63 in `build.gradle.kts`. Remove the override once Spring Boot manages a fixed
  Tomcat.
- **Spring Framework** (`spring-webmvc` 6.2.19): CVE-2026-47884 (XsltView) and
  CVE-2026-47890 (Server-Sent Events with views). These are fixed only in Spring
  Framework 7 / Spring Boot 4; no fixed 6.2.x OSS release exists.
  - hookrelay is a JSON-only API and uses neither XsltView nor SSE or view rendering,
    so neither code path is reachable.
  - The project owner **accepted the risk** on 2026-12-14. Both CVEs are listed in
    `.trivyignore` with a reason and an expiry of **2027-03-31**. After that date the
    scan fails again, which forces a revisit, ideally the Spring Boot 4 migration.

Policy: an accepted CVE always needs a written reason, the owner's decision and an
expiry date in `.trivyignore`.


## Addendum (E8): accepted CVEs closed

The Spring Boot 4 migration (ADR-009) moved hookrelay to Spring Framework 7 and a
Boot-managed Tomcat 11. CVE-2026-47884 and CVE-2026-47890 are fixed there, the
`tomcat.version` override is removed, and both entries are deleted from
`.trivyignore`. There are no accepted vulnerabilities now. The policy above still
applies to any future entry.
