# HookrelayDown

## What it means

Prometheus cannot scrape the app (`up{job="hookrelay"} == 0`) for 2 minutes. No webhooks are being accepted or delivered, and all other alerts are blind.

## Likely causes

- App crashed or is restarting (OOM, bad config, failed migration).
- PostgreSQL or RabbitMQ unreachable, failing health checks.
- Scrape fails: wrong or rotated API key (`/actuator/prometheus` returns 401), network change.

## Investigate

- `docker compose ps` and `docker compose logs app --tail=200`.
- `curl -i localhost:8080/actuator/health` (public) and `curl -i -H "Authorization: Bearer $KEY" localhost:8080/actuator/prometheus`.
- Prometheus UI, Status > Targets: read the error for target `hookrelay` (a 401 means key problem, connection refused means app down).
- PromQL: `up{job="hookrelay"}`, `changes(process_start_time_seconds[1h])`.

Use `$KEY` for a valid API key.

## Mitigate

- Restart the app: `docker compose restart app`.
- Fix the credentials in `prometheus.yml` if the scrape returns 401.
- Restore PostgreSQL/RabbitMQ if health reports them down. Deliveries are durable in PostgreSQL, so nothing is lost; the poller resumes on start.

## Escalate

Escalate to the service owner when: The app does not stay up after a restart, or the outage lasts more than 15 minutes.
