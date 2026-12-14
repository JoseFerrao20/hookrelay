# HookrelayDlqNotEmpty

## What it means

The dead-letter queue (`hookrelay_queue_messages{queue="dlq"}`) has held messages for more than 5 minutes. Messages land there when the worker rejects them.

## Likely causes

- Poison messages the worker cannot process (bad payload, missing delivery).
- A bug or exception in the worker after retries on the broker side.
- Deliveries marked DEAD whose messages were dead-lettered.

## Investigate

- PromQL: `hookrelay_queue_messages{queue="dlq"}` and `hookrelay_queue_messages{queue="work"}`.
- Peek with the admin API (does not consume): `curl -H "Authorization: Bearer $ADMIN_KEY" 'localhost:8080/api/v1/admin/dlq?limit=20'`. Read `deadReason`, `deathCount` and `bodyPreview`.
- RabbitMQ management UI (port 15672) also works: open the DLQ, use Get messages (requeue enabled).
- Logs: errors from the worker around the same time; find the `deliveryId`.
- API: `curl -H "Authorization: Bearer $KEY" 'localhost:8080/api/v1/deliveries?status=DEAD'`.

Use `$KEY` for a valid API key and `$ADMIN_KEY` for an admin key (DLQ and audit routes need it; without admin keys configured they answer 403).

## Mitigate

- Fix the cause (code or data), then redrive: `curl -X POST -H "Authorization: Bearer $ADMIN_KEY" -H 'Content-Type: application/json' localhost:8080/api/v1/admin/dlq/redrive -d '{"limit":100}'`. Messages are republished unchanged; stale ones are dropped by the version claim, so redrive is safe.
- If the messages are obsolete, purge: `curl -X POST -H "Authorization: Bearer $ADMIN_KEY" -H 'Content-Type: application/json' localhost:8080/api/v1/admin/dlq/purge -d '{"confirm":"PURGE"}'`.
- Afterwards check `hookrelay_queue_messages{queue="dlq"}` and `curl -H "Authorization: Bearer $ADMIN_KEY" 'localhost:8080/api/v1/admin/audit?action=dlq.redrive'` (or `dlq.purge`).
- The database is the source of truth: due deliveries are republished by the poller, so purging a DLQ message does not lose a delivery that is still pending.
- For dead deliveries, use the retry procedure in the HookrelayDeadDeliveries runbook.

## Escalate

Escalate to the service owner when: The DLQ keeps growing, or messages come back to it after requeue.
