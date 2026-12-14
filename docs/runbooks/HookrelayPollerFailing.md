# HookrelayPollerFailing

## What it means

The poller reported failed cycles (`increase(hookrelay_poller_failures_total[5m]) > 0`) for 5 minutes. The poller leases due rows and publishes them to RabbitMQ; while it fails, due deliveries are not dispatched.

## Likely causes

- PostgreSQL unavailable or slow (lease query failing).
- RabbitMQ unavailable, publish failing.
- Application bug raised in the poll cycle.

## Investigate

- PromQL: `rate(hookrelay_poller_failures_total[5m])`, `rate(hookrelay_poller_published_total[5m])`, `hookrelay_deliveries_due`.
- Logs: poller errors and stack traces (the poller logs without a `deliveryId`).
- `curl localhost:8080/actuator/health` for database and broker status.
- RabbitMQ management UI (port 15672): connection and queue state.

Use `$KEY` for a valid API key.

## Mitigate

- Restore PostgreSQL or RabbitMQ. The poller recovers on its own on the next cycle.
- Restart the app if it does not recover: `docker compose restart app`.
- Expect HookrelayDeliveryLag to fire if the outage is long; it clears once the backlog drains.

## Escalate

Escalate to the service owner when: Failures continue after both dependencies are healthy, or the stack trace points to a code bug.
