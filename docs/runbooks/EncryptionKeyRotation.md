# Encryption key rotation

No alert fires for this; an operator starts it. It replaces the key that
encrypts endpoint signing secrets at rest (ADR-010). Webhook receivers notice
nothing: the signing secrets themselves do not change.

## When

- Scheduled rotation, for example yearly.
- A suspected key compromise (see below).

## Before you start

- Backups of the database are current, and the old key is backed up in your
  secret manager.
- Every instance runs the E9 version or later.
- You have the admin key (`$HOOKRELAY_ADMIN_API_KEY`) and the base URL.

## Procedure

Variables: `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEYS` (list of `<id>:<base64>`)
and `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_PRIMARY_KEY_ID`. The legacy
`HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEY` is the key with id `v1`.

1. **Generate** the key and choose an id (`^[a-z0-9][a-z0-9-]{0,31}$`):

   ```bash
   NEW_KEY=$(openssl rand -base64 32)    # store it in your secret manager
   # id for example: k2027-01
   ```

2. **Distribute.** Add `k2027-01:<NEW_KEY>` to
   `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEYS` on every instance, keep the
   primary as it is, and do a rolling restart. Check each instance:

   ```bash
   curl -s http://<instance>:8080/api/v1/admin/encryption \
     -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"
   # configuredKeyIds contains "k2027-01"; primaryKeyId is still "v1"
   ```

3. **Switch.** Set `HOOKRELAY_SECURITY_SECRET_ENCRYPTION_PRIMARY_KEY_ID=k2027-01`
   on every instance and do a rolling restart. New and rotated secrets are now
   written with the new key.

   ```bash
   curl -s http://<instance>:8080/api/v1/admin/encryption \
     -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"
   # primaryKeyId is "k2027-01"; storedValues still lists "v1"
   ```

   Step 2 must be complete before step 3. While the rolling restart of step 3
   runs, an instance with the new primary writes `v2:k2027-01:` values that an
   instance without that key could not read.

4. **Re-encrypt.** Repeat until `pendingReencryption` is 0:

   ```bash
   curl -s -X POST http://localhost:8080/api/v1/admin/encryption/reencrypt \
     -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"
   # {"primaryKeyId":"k2027-01","reencrypted":15,"skipped":0,"failed":0,"pendingReencryption":0}
   ```

   Watch the gauge: `hookrelay_encryption_secrets{key_id="v1"}` falls to 0 and
   disappears, while `hookrelay_encryption_secrets{key_id="k2027-01"}` takes the
   count.

5. **Retire.** Remove the old key (`HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEY`, or
   its entry in the list) from every instance and do a rolling restart. Check
   the result:

   ```bash
   curl -s http://localhost:8080/api/v1/admin/encryption \
     -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"
   # configuredKeyIds is ["k2027-01"]
   ```

   Keep the old key in the secret manager until a database backup taken before
   step 4 has expired.

## Suspected compromise

Run the same procedure without delay. Then rotate every endpoint signing secret
with the endpoint API, because whoever had the old key and a copy of the
database could read them:

```bash
curl -s -X POST http://localhost:8080/api/v1/endpoints/<ENDPOINT_ID>/secret/rotate \
  -H "Authorization: Bearer $HOOKRELAY_API_KEY"
```

Tell receivers about the grace period, during which two signatures are sent.

## Rollback to 0.2.0

0.2.0 must never start against a database that holds `v2:` values. Its backfill
would take them for plaintext and encrypt them again; the signing secret would
become the ciphertext and every webhook to those endpoints would carry a wrong
signature. The safe sequence:

1. Keep both keys configured (add the legacy key back if you retired it) and
   set the primary to `v1`. Rolling restart.
2. Re-encrypt until `pendingReencryption` is 0 (every value is then `v1:`).
3. Only then deploy 0.2.0.

## Troubleshooting

- **The app refuses to start** with "N stored endpoint secret value(s) use
  encryption key id(s) [...] that are not configured". A stored value uses a key
  that is not configured here, usually because a key was retired before
  re-encryption finished. Add the key back (same id, same bytes), start, finish
  step 4, then retire again.
- **`failed` above 0 on re-encrypt.** Those values cannot be decrypted with any
  configured key. The log names the endpoint id and key id (never key material).
  Check that the key with that id is correct. If the key is lost, the secret
  cannot be recovered: rotate it with `{"graceSeconds": 0}` (a grace period
  would keep the unreadable value as the previous secret and deliveries would
  fail), then give the receiver the new secret.
- **`pendingReencryption` stays above 0.** A row changed during the run and was
  skipped. Run the re-encrypt call again.
