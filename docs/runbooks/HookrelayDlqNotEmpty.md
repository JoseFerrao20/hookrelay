# HookrelayDlqNotEmpty

## What it means

The dead-letter queue (`hookrelay_queue_messages{queue="dlq"}`) has held messages for more than 5 minutes. Messages land there when the worker rejects them.

## Likely causes

- Poison messages the worker cannot process (bad payload, missing delivery).
- A bug or exception in the worker after retries on the broker side.
- Deliveries marked DEAD whose messages were dead-lettered.

## Investigate

- PromQL: `hookrelay_queue_messages{queue="dlq"}` and `hookrelay_queue_messages{queue="work"}`.
- RabbitMQ management UI (port 15672): open the DLQ, use Get messages (requeue enabled) to inspect headers and body.
- Logs: errors from the worker around the same time; find the `deliveryId`.
- API: `curl -H "Authorization: Bearer $KEY" 'localhost:8080/api/v1/deliveries?status=DEAD'`.

Use `$KEY` for a valid API key.

## Mitigate

- Fix the cause (code or data), then move the messages back with the RabbitMQ shovel or purge the DLQ if they are obsolete.
- The database is the source of truth: due deliveries are republished by the poller, so purging a DLQ message does not lose a delivery that is still pending.
- For dead deliveries, use E6 replay once available.

## Escalate

Escalate to the service owner when: The DLQ keeps growing, or messages come back to it after requeue.
