# 0011. API keys in the database

## Status

Accepted

## Date

2026-12-18

## Context

API keys come from configuration only (ADR-005). Adding, rotating or revoking a
key means changing the environment and restarting every instance, and a leaked
key stays valid until the restart finishes. Operators need to manage keys at
runtime, with an audit trail, without losing the simple bootstrap that
configuration keys give.

## Decision

- **Server-generated keys.** `hrk_` plus the unpadded base64url of 32 bytes from
  `SecureRandom` (47 characters). Clients never choose a key. The plaintext is
  returned once, in the create response.
- **Hash storage.** Table `api_keys` (migration V6) stores the SHA-256 of the
  key (`key_hash`) and a display prefix (`hrk_` plus 6 characters). A fast hash
  is enough: the key has 256 bits of entropy, so there is nothing to brute-force.
- **Two sources.** Configuration keys (`HOOKRELAY_SECURITY_API_KEYS`,
  `HOOKRELAY_SECURITY_ADMIN_API_KEYS`) stay and are checked first, in memory.
  The database is the second source. At least one configuration key is still
  required, which keeps a break-glass way in when the database holds no usable
  admin key.
- **One name space.** A key name is unique across the database (revoked rows
  included) and configuration names, derived `key-<fingerprint>` names
  included. A startup check fails on a clash (name or hash). Names are the
  principal: the audit `actor`, the rate-limit bucket and the `key` tag of
  `hookrelay.api.rate_limited`. That tag's cardinality is now the number of keys,
  revoked ones included. This is acceptable for the expected number of keys, but
  it is no longer a small fixed set.
- **Per-instance cache.** Lookups by hash are cached for
  `HOOKRELAY_SECURITY_API_KEY_CACHE_TTL` (default `10s`, at most 10,000
  entries, misses included). Expiry is checked on every request. Revoking evicts
  the hash on the instance that handled it; other instances follow within the TTL.
- **Revoke, never delete.** Revoked rows stay for the audit trail. State is
  derived: `REVOKED`, `EXPIRED` or `ACTIVE`.
- **Admin API and audit.** `/api/v1/admin/api-keys` creates, lists, reads and
  revokes. `api_key.create` and `api_key.revoke` are audited, without key
  material. The gauge `hookrelay_api_keys{state}` counts database keys.

## Alternatives considered

- **bcrypt or argon2 hashes.** Needed for low-entropy passwords, but they cost a
  slow hash on every request, and these keys have 256 bits.
- **All keys in the database, no configuration keys.** No way in on a fresh
  install and a harder upgrade.
- **Client-chosen keys.** Weak keys and no uniform format.
- **Cache invalidation over RabbitMQ.** More moving parts than a short TTL;
  possible future work.
- **Deleting rows.** Loses the audit trail and frees names for reuse.

## Consequences

- Revocation takes up to the cache TTL on other instances; set the TTL to `0`
  to disable the cache at the cost of one query per request.
- A database outage makes database keys fail (401) while configuration keys
  keep working. The failure is logged, never a 500.
- `last_used_at` is updated at most once per 60 s per key.
- Create database keys only after every instance runs this version: 0.3.0
  instances reject them.
- Rollback to 0.3.0 is possible. Flyway ignores the future migration V6, the
  `api_keys` table stays, database keys stop working and configuration keys keep
  working. Upgrading again brings the database keys back.
- Metric cardinality of `hookrelay.api.rate_limited{key}` grows with the number
  of keys ever created.
