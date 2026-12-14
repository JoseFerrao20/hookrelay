# 0007. Admin and replay

## Status

Accepted

## Date

2026-12-14

## Context

Operators need to recover from incidents (a receiver outage, a bad deploy, a
poisoned queue) without editing the database. Two different needs hide under
"resend": finishing a delivery that never succeeded, and intentionally sending an
event again, even after it succeeded. Bulk and recovery operations are powerful,
so they need a stricter role, and every state change needs an audit trail.

## Decision

**Retry vs replay.** A *retry* re-queues an existing `DEAD` or `FAILED` delivery.
It keeps the delivery id, so a receiver that dedupes on `Hookrelay-Delivery-Id`
still dedupes, which is correct because the delivery never succeeded. A *replay*
creates a **new delivery** with a new id for an event, with `replay_of` pointing
at the previous delivery of the same (event, endpoint). Receivers see a new
delivery id, so they process it again, which is the intent. Replays carry the
header `Hookrelay-Replay-Of` (not signed); `Hookrelay-Event-Id` stays the same.

**Fresh budget through `attempt_offset`.** A retry sets
`attempt_offset = attempt_count`. `RetryPolicy` uses `attempt - attempt_offset`
to decide exhaustion and as the backoff exponent, so the retried delivery gets a
full budget and starts at the initial delay. `attempt_count` and
`Hookrelay-Attempt` keep growing, so the attempt history stays continuous.

**Widened `PENDING`.** `PENDING` now means "waiting for an attempt that is not an
automatic retry": a new delivery or one requeued by an operator. `FAILED` still
means "automatic retry scheduled". A retry also bumps `version`, which drops any
in-flight message through the existing version claim.

**Partial unique index.** Replays need several deliveries per (event, endpoint),
so the E1 unique constraint is replaced by a unique index on
`(event_id, endpoint_id) WHERE replay_of IS NULL`. Fan-out still creates exactly
one original delivery per subscriber; only replays may add more.

**Named keys and the admin role.** Keys are `<key>` or `<name>:<key>`. The name
(or a fingerprint `key-<8 hex of sha256>` for plain keys) is the principal and the
audit actor; the key itself is never logged or stored in the audit log. A second
list, `HOOKRELAY_SECURITY_ADMIN_API_KEYS`, grants `ROLE_ADMIN` on top of
`ROLE_API`. Bulk retry, endpoint recovery, DLQ and audit routes need the admin
role. With no admin keys configured, those routes answer `403` for everyone.

**Audit model.** Every state-changing API operation (endpoint create, update,
delete and secret rotation, single and bulk retry, replay, recovery, DLQ redrive
and purge) writes a row to `audit_log` in the same transaction as the change, so
a rollback leaves no row. DLQ operations are not transactional with the database,
so their row is written after the broker operation, with the resulting count.
Event ingestion and reads are not audited. `details` holds filters, flags, counts
and the names of changed fields. It never holds secrets, keys, payloads or full
URLs (a URL change records only `"urlChanged": true`). The row also stores the
request id.

**DLQ redrive safety.** Redrive republishes each message unchanged to the work
exchange and acks the original after a publisher confirm. If a message is stale
(the delivery moved on, so `version` no longer matches), the version claim drops
it without sending anything. Peek uses get-then-nack-with-requeue, so it never
loses a message, though the order may change.

**Limits.** There are no scopes beyond admin, no UI, and no rate limit on replays
or recovery until E7. Deleting events or deliveries (retention) is also E7.

## Alternatives

- **Retry by creating a new delivery.** Simpler model, but receivers could not
  tell a retry from an intentional re-send, and dedupe on the delivery id would
  break. Rejected.
- **Replay that reuses the delivery id.** Receivers that dedupe would silently
  drop it, which defeats replay after success. Rejected.
- **Reset `attempt_count` on retry.** Loses the attempt history and the
  continuity of `Hookrelay-Attempt`. The offset keeps both.
- **Keys and roles in the database.** More flexible, but needs key management and
  hashing; out of scope. Config-based keys keep E6 small.
- **Audit through logs only.** Not queryable and not transactional. A table is.
- **Always requeue the DLQ with a RabbitMQ shovel.** Works without the app, but
  gives no audit entry and no confirm; kept as a manual fallback.

## Consequences

- Operators can recover by API alone, and every change is attributable to a key
  name and a request id.
- Receivers must understand that a replay is a new delivery id; the README tells
  them to use `Hookrelay-Replay-Of` and the event id to decide.
- The query for "all deliveries of an event" can now return several rows per
  endpoint; the new indexes keep it cheap.
- A large replay or recovery can flood a receiver, since nothing limits it before
  E7. Use `dryRun` and `limit`.
- The admin role is coarse: an admin key can do everything. Rotate admin keys like
  any credential and keep them separate from the keys used by producers.
