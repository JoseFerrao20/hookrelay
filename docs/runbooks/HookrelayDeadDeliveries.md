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

Use `$KEY` for a valid API key and `$ADMIN_KEY` for an admin key (bulk and audit routes need it).

## Mitigate

- Fix or re-enable the receiver or endpoint.
- Dead deliveries stay stored for inspection. Once the cause is fixed, retry them (same delivery id, fresh retry budget).
- One delivery: `curl -X POST -H "Authorization: Bearer $KEY" localhost:8080/api/v1/deliveries/<ID>/retry`.
- Many deliveries, dry run first:
  `curl -X POST -H "Authorization: Bearer $ADMIN_KEY" -H 'Content-Type: application/json' localhost:8080/api/v1/admin/deliveries/retry -d '{"status":"DEAD","endpointId":"<ENDPOINT_ID>","dryRun":true}'`.
  Check `matched`, then repeat with `"dryRun":false` (`limit` defaults to 1000). Deleted or disabled endpoints are skipped, so enable the endpoint first.
- If the events were never delivered at all, or the endpoint was down for a window, use endpoint recovery: `POST /api/v1/admin/endpoints/<ENDPOINT_ID>/recover` with `from`, `to` and `dryRun` (see the README, Admin & replay).
- Verify afterwards: `curl -H "Authorization: Bearer $ADMIN_KEY" 'localhost:8080/api/v1/admin/audit?action=delivery.bulk_retry'` and watch `hookrelay_deliveries_completed_total{status="succeeded"}`.

## Escalate

Escalate to the service owner when: Many deliveries die for many endpoints at once (likely a platform issue), or `blocked` appears for URLs you did not expect.
