# HookrelayDeadDeliveries

## What it means

At least one delivery reached `DEAD` in the last 15 minutes (`hookrelay_deliveries_completed_total{status="dead"}`). The `reason` label says why: `exhausted`, `gone`, `endpoint_disabled`, `endpoint_deleted` or `blocked`.

## Likely causes

- `exhausted`: the receiver kept failing until retries ran out.
- `gone`: the receiver answered 410.
- `endpoint_disabled` / `endpoint_deleted`: the endpoint was turned off.
- `blocked`: the URL resolved to a forbidden address (SSRF guard).

## Investigate

- PromQL: `sum by (reason) (increase(hookrelay_deliveries_completed_total{status="dead"}[1h]))`.
- API: `curl -H "Authorization: Bearer $KEY" 'localhost:8080/api/v1/deliveries?status=DEAD'`, then fetch the delivery and its attempts.
- Logs: search `Delivery dead` (WARN) and read `reason`; correlate with `deliveryId`.
- Check the receiver's own health and the endpoint URL.

Use `$KEY` for a valid API key.

## Mitigate

- Fix or re-enable the receiver or endpoint.
- Dead deliveries stay stored for inspection. Once the cause is fixed, replay them with the E6 replay feature (not available before E6; until then re-send the event).

## Escalate

Escalate to the service owner when: Many deliveries die for many endpoints at once (likely a platform issue), or `blocked` appears for URLs you did not expect.
