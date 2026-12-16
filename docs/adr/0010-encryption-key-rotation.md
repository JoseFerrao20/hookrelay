# 0010. Encryption key rotation

## Status

Accepted

## Date

2026-12-16

## Context

Endpoint signing secrets are encrypted at rest with AES-256-GCM (ADR-005) under
one key, `hookrelay.security.secret-encryption-key`. That key cannot change
without re-creating every secret, and a suspected leak or a yearly rotation
policy has no clean answer. Rotation must work online: no downtime, and no change
for webhook receivers, whose signing secrets stay the same.

## Decision

- **Keyring.** Several keys are configured at once, each with an id
  (`hookrelay.security.secret-encryption-keys`, entries `<id>:<base64>`). One is
  the primary (`hookrelay.security.secret-encryption-primary-key-id`) and
  encrypts new values; every configured key can decrypt. The legacy property
  keeps working and is the key with id `v1`.
- **Versioned format.** `v2:<keyId>:<base64(nonce || ciphertext || tag)>` names
  its key. `v1:` values keep working, and with primary `v1` the app writes `v1:`
  exactly as 0.2.0 does, so with no configuration change nothing differs.
- **Explicit re-encryption.** `POST /api/v1/admin/encryption/reencrypt` moves
  every value not under the primary to the primary, in batches, with
  conditional updates. `GET /api/v1/admin/encryption` and the gauge
  `hookrelay.encryption.secrets{key_id}` show how many values each key protects.
- **Startup check.** The app refuses to start if a stored value uses a key id
  that is not configured, so a key cannot be retired too early.
- **AAD unchanged.** The endpoint id stays the additional authenticated data.

The procedure is distribute, switch primary, re-encrypt, retire
([runbook](../runbooks/EncryptionKeyRotation.md)).

## Alternatives

- **Automatic background re-encryption.** During a rolling change of the primary,
  instances with different primaries would re-encrypt values back and forth.
  An operator-triggered run is predictable.
- **Envelope encryption with a KMS.** Better at scale, but it adds an external
  dependency. Future work.
- **pgcrypto in the database.** The key would reach the database, which is what
  encryption at rest is meant to avoid.
- **Offline re-encryption in a maintenance window.** Simple, but has downtime.

## Consequences

- Every instance must have the new key before any instance makes it primary, or
  an instance could meet a value it cannot read.
- 0.2.0 must never start against a database that holds `v2:` values: its
  backfill would take them for plaintext and encrypt them again, and webhooks
  would carry wrong signatures. To roll back, set the primary to `v1`,
  re-encrypt until nothing is pending, and only then deploy 0.2.0.
- The status endpoint shows the configuration of the instance that answers, and
  the counts of the shared database.
- No migration: the new format fits the existing `VARCHAR(255)` columns.
