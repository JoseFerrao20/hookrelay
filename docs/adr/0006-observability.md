# 0006. Observability

## Status

Accepted

## Date

2026-12-14

## Context

By E4 hookrelay delivers, retries, signs and dead-letters webhooks, but an
operator cannot tell from outside whether deliveries flow, how fast, how many
fail, or whether work is stuck. We need metrics, correlated logs and traces,
alerts that point to runbooks, and a local stack to try it all, without adding
heavy dependencies or leaking data to receivers.

## Decision

**Metrics.** We use Micrometer with the Prometheus registry. The exact catalogue
is in [`docs/contracts/E5.md`](../contracts/E5.md) section 3 (events ingested,
deliveries created and completed, attempts and their duration, end-to-end
latency, backlog, due count, oldest due age, queue depths, poller counters). A
common tag `application="hookrelay"` is added to every series. The
**cardinality rule** is strict: tag values come from small fixed sets (outcome,
status class, status, reason, queue, result). Ids, URLs, hosts, event types,
secrets and error messages are never tag values.

**Sampled gauges.** Backlog, due count, oldest due age and queue depths are
refreshed by a scheduled `MetricsSampler` every 15 seconds into in-memory
values. They are never computed per scrape, so scraping stays cheap and cannot
load PostgreSQL or RabbitMQ, however many Prometheus instances scrape. If the
queue lookup fails, the last value is kept.

**Scraping.** `/actuator/prometheus` requires the API key. Prometheus scrapes it
with bearer credentials. Health and info stay public.

**Logs.** We use Spring Boot's built-in structured logging with the ECS format
in containers, with no extra dependency; local `bootRun` stays human-readable. A
`RequestIdFilter` accepts a valid `X-Request-Id` or generates a UUID, puts it in
the MDC and echoes it in the response, including on 401. The worker adds
`deliveryId`, `eventId`, `endpointId` and `attempt` to the MDC while it handles a
message. Secrets, payloads and response bodies are never logged.

**Tracing.** Micrometer Tracing with OpenTelemetry exports over OTLP. It is off
by default and the app runs without an exporter. When on, observation is enabled
on the RabbitMQ template and listener, so a trace flows from the poller publish
to the worker consume. The `tasks.scheduled.execution` observation is dropped so
the 1-second tick does not create a trace per second; the poller opens a manual
observation only when it leased rows. The outbound `RestClient` has no
`ObservationRegistry`, so no `traceparent` or `b3` header ever reaches a
receiver.

**Alerts and runbooks.** Six alerts in
`observability/prometheus/alerts.yml` (down, delivery lag, dead deliveries, DLQ
not empty, high failure rate, poller failing) each link to a runbook in
`docs/runbooks/`. CI validates them with `promtool`.

**Local stack.** A compose profile `observability` runs Prometheus, Grafana with
a provisioned overview dashboard, and Jaeger. `make up-obs` starts it.

## Alternatives

- **Querying PostgreSQL and RabbitMQ on every scrape.** Always fresh, but scrape
  cost scales with scrapers and a slow database makes metrics fail. Rejected.
- **Unauthenticated metrics endpoint or a separate management port.** Simpler
  for Prometheus, but a second exposure surface to secure. We reuse the API key.
- **Logback JSON encoder or Logstash dependency.** More control, but Boot's
  built-in structured logging is enough and adds no dependency.
- **Tracing on by default.** Useful, but needs a collector and costs overhead.
  Off by default keeps `bootRun` and tests quiet.
- **Propagating trace context to receivers.** Would help receivers, but leaks
  internal ids to third parties. Rejected.
- **Hosted monitoring and SLO burn-rate alerting.** Out of scope; SLOs are E7.

## Consequences

- Operators get a fixed, documented set of series; dashboards and alerts depend
  on these names, so renaming a metric requires updating both.
- Gauges can be up to one sample interval stale.
- Prometheus needs the API key, so rotating it means updating the scrape config.
- Correlating a delivery across logs and traces is possible via `deliveryId`
  and `requestId`.
- Alert thresholds are fixed starting points and may need tuning per deployment.
