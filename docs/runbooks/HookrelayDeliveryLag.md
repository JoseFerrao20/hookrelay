# HookrelayDeliveryLag

## What it means

The oldest due delivery (`hookrelay_deliveries_oldest_due_age_seconds`) is older than 300s for 5 minutes. Due work is not being picked up or processed.

## Likely causes

- Poller not publishing (see HookrelayPollerFailing) or dispatch disabled.
- Workers stalled or too slow: slow receivers saturating the worker threads.
- RabbitMQ down or the work queue blocked.
- Traffic burst larger than worker throughput.

## Investigate

- PromQL: `hookrelay_deliveries_due`, `hookrelay_deliveries_oldest_due_age_seconds`, `rate(hookrelay_poller_published_total[5m])`, `hookrelay_queue_messages{queue="work"}`.
- `rate(hookrelay_delivery_attempts_total[5m])` by outcome, and p95 of `hookrelay_delivery_attempt_duration_seconds_bucket`.
- API: `curl -H "Authorization: Bearer $KEY" 'localhost:8080/api/v1/deliveries?status=PENDING'` and `status=FAILED`.
- RabbitMQ management UI (port 15672): consumers on the work queue, unacked messages.
- Logs: filter `Delivery attempt finished` and look at `durationMs`; follow one `deliveryId`.

Use `$KEY` for a valid API key.

## Mitigate

- If the poller fails, follow the HookrelayPollerFailing runbook.
- If workers are slow, check which receivers time out; disable the offending endpoint to free capacity.
- If RabbitMQ is the problem, restore it. Leases expire and the poller republishes.

## Escalate

Escalate to the service owner when: Lag keeps growing after the mitigations, or the poller and RabbitMQ are healthy but nothing is consumed.
