# API key management

No alert fires for this; an operator does it. It manages API keys stored in the
database (ADR-011). Keys from configuration are not listed or changed here; they
change with the environment and a rolling restart.

Variables used below: `$HOOKRELAY_ADMIN_API_KEY` (an admin key, from
configuration or the database) and the base URL `http://localhost:8080`.

## Create a key for a client

```bash
curl -s -X POST http://localhost:8080/api/v1/admin/api-keys \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"name":"billing-service","role":"API","description":"Billing service, prod","expiresAt":"2027-12-31T00:00:00Z"}'
# 201, Location: /api/v1/admin/api-keys/<id>
# {"id":"...","name":"billing-service","role":"API","prefix":"hrk_Ab3dE9","state":"ACTIVE",...,"key":"hrk_..."}
```

- `name` (`^[a-z0-9][a-z0-9-]{0,39}$`) and `role` (`API` or `ADMIN`) are required.
  `description` and `expiresAt` are optional; `expiresAt` must be in the future.
- The `key` field is shown **once**. It is not stored and cannot be read again.
  Hand it to the client over a secure channel and let them store it in their
  secret store. If it is lost, create a new key.
- The name appears as the audit `actor` and in rate-limit metrics. Pick one per
  client.

## Rotate a client's key

1. Create a new key with a new name (for example `billing-service-2`).
2. Deploy it to the client.
3. Check that the new key is used, and the old one no longer is:

   ```bash
   curl -s http://localhost:8080/api/v1/admin/api-keys/<ID> \
     -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"
   # lastUsedAt is recent for the new key and stops moving for the old one
   ```

   `lastUsedAt` is updated at most once a minute.
4. Revoke the old key (next section).

## Revoke a leaked key

```bash
curl -s -X POST http://localhost:8080/api/v1/admin/api-keys/<ID>/revoke \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"
# 200, "state":"REVOKED", "revokedAt", "revokedBy"
```

The instance that handled the call rejects the key at once. Other instances
cache lookups and follow within `HOOKRELAY_SECURITY_API_KEY_CACHE_TTL` (default
10 seconds). Revoking an already revoked key changes nothing. Revoked rows are
kept.

Then check what the key did; the audit `actor` is the key name:

```bash
curl -s 'http://localhost:8080/api/v1/admin/audit?actor=billing-service&size=50' \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"
```

If the key was an `ADMIN` key, review every admin action it made, and rotate
endpoint secrets it may have read.

To find a key id by name or prefix:

```bash
curl -s 'http://localhost:8080/api/v1/admin/api-keys?state=ACTIVE&size=100' \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"
```

The list holds database keys only, newest first, and never the key itself.
Filters: `state` (`ACTIVE`, `EXPIRED`, `REVOKED`) and `role`.

## Move off configuration keys

1. Create a database key for each client that uses a configuration key.
2. Switch the clients to the new keys and check `lastUsedAt`.
3. Remove those entries from `HOOKRELAY_SECURITY_API_KEYS` and
   `HOOKRELAY_SECURITY_ADMIN_API_KEYS`, then do a rolling restart.
4. Keep at least one configuration admin key as break-glass access. The app
   refuses to start with none, and it is the way in when the database is down.

Create database keys only after every instance runs a version that supports
them; older instances reject them.

## Expired keys

An expired key gets 401, like an unknown one. Find them and replace them:

```bash
curl -s 'http://localhost:8080/api/v1/admin/api-keys?state=EXPIRED' \
  -H "Authorization: Bearer $HOOKRELAY_ADMIN_API_KEY"
```

Create a replacement and deploy it as in "Rotate a client's key". Expired keys
cannot be extended; the old row stays for the audit trail.

## Troubleshooting

- **The app refuses to start** with "API key name 'x' is used both in
  configuration and in the database. Rename the configured key; see
  docs/runbooks/ApiKeyManagement.md". Rename the configuration key (or remove
  it if the client moved to the database key) and start again.
- **The app refuses to start** with "A configured API key (name 'x') is also
  stored in the database. Remove it from configuration; see
  docs/runbooks/ApiKeyManagement.md". Remove the entry from configuration.
- **The app refuses to start** with "configure at least one API key
  (hookrelay.security.api-keys or hookrelay.security.admin-api-keys)". Add a
  configuration key; see "Move off configuration keys".
- **Database keys return 401 while the database is down.** Configuration keys
  keep working. Use the break-glass admin key until the database is back.
- **409 on create.** The name is taken. Names are unique across database keys
  (revoked ones too) and configuration key names, including derived
  `key-<fingerprint>` names. Choose another name.
- **A revoked key still works for a few seconds** on another instance: the cache
  TTL. Set `HOOKRELAY_SECURITY_API_KEY_CACHE_TTL=0` to remove the delay at the
  cost of one query per request.
