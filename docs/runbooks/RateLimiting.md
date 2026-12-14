# Rate limiting and body size limits

No alert fires for this; clients report it, or you see it in the metrics. Use
this page when a client gets `429 Too Many Requests` or `413 Payload Too Large`.

## What it means

- `429`: the API key exceeded its token bucket (`hookrelay.limits.api.rate`
  tokens per second, `burst` bucket size; defaults 100 and 200). The response
  has `Retry-After` (whole seconds). The limit is per key name and **per
  instance**, so behind N instances a key may reach up to N times the rate.
- `413`: the request body on `/api/v1/**` is larger than
  `hookrelay.limits.max-body-bytes` (default 262144, 256 KiB).

## Investigate

- Rate limited requests per key (the `key` tag is the key name):
  `sum by (key) (rate(hookrelay_api_rate_limited_total[5m]))`
- Oversized requests: `rate(hookrelay_api_payload_too_large_total[5m])`
- Compare with ingest: `rate(hookrelay_events_ingested_total[5m])`
- Logs: filter by `X-Request-Id` from the client's response.

## Mitigate

- A client in a retry loop: ask it to honour `Retry-After` and use backoff with
  jitter. Spread bulk submissions over time.
- A legitimate higher rate: raise `HOOKRELAY_LIMITS_API_RATE` and
  `HOOKRELAY_LIMITS_API_BURST` and restart (rolling). Check the database and
  broker can take the load first (see the deployment guide).
- Use a separate key per producer, so one noisy producer cannot exhaust
  another's bucket.
- Large payloads: send a reference (URL or id) instead of the data. Raise
  `HOOKRELAY_LIMITS_MAX_BODY_BYTES` only if receivers can accept larger bodies.
- The limit can be turned off with `HOOKRELAY_LIMITS_API_ENABLED=false`; do that
  only if a proxy in front enforces its own limits.

## Escalate

Escalate to the service owner when a key is rate limited continuously for more
than 30 minutes with no abusive client, which means capacity needs review.
