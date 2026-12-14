# HookrelayHighFailureRate

## What it means

More than 50% of delivery attempts failed over 10 minutes, with at least 0.1 attempts/s of traffic. `failed` covers non-2xx responses, I/O errors and timeouts (not `blocked` or `skipped`).

## Likely causes

- A large receiver is down or returning 5xx.
- Outbound network or DNS problem from the app.
- A bad deploy on the sender side (wrong URLs, headers).
- Receivers rejecting signatures (4xx) after a secret rotation.

## Investigate

- PromQL: `sum by (status_class) (rate(hookrelay_delivery_attempts_total{outcome="failed"}[10m]))`.
- Ratio: `sum(rate(hookrelay_delivery_attempts_total{outcome="failed"}[10m])) / sum(rate(hookrelay_delivery_attempts_total[10m]))`.
- API: `curl -H "Authorization: Bearer $KEY" 'localhost:8080/api/v1/deliveries?status=FAILED'` and inspect attempts of a few deliveries to find the common endpoint.
- Logs: `Delivery attempt finished` with `outcome=failed`, grouped by `statusClass`.

Use `$KEY` for a valid API key.

## Mitigate

- If it is a single receiver, contact its owner or disable the endpoint. Retries with backoff continue meanwhile.
- If it is outbound networking, fix DNS/egress.
- If 4xx after a secret rotation, check the receiver verifies with the new secret.

## Escalate

Escalate to the service owner when: The failure ratio is high for endpoints you do not own, or egress is broken and retries are about to exhaust.
