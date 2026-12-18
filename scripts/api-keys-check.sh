#!/usr/bin/env bash
# End-to-end check of database API keys against the local compose stack (docs/contracts/E10.md §4.2).
# Needs the full stack (make up-all). Restarts only the app container (step 4).
# Usage: scripts/api-keys-check.sh [BASE_URL] [SINK_URL]
#   defaults: http://localhost:8080 http://localhost:8090
# The audit step also proves a repeated revoke wrote no second row (exactly one api_key.revoke entry).
# Env: HOOKRELAY_API_KEY, HOOKRELAY_ADMIN_API_KEY (same dev-only defaults as smoke-test.sh)
# Never prints a full key: every output line is filtered for the hrk_ key format. Key names are unique
# per run (check-<epoch>-<hex>), so the script can be re-run; revoked rows stay in the database by design.
set -euo pipefail

BASE_URL="${1:-http://localhost:8080}"
BASE_URL="${BASE_URL%/}"
SINK_URL="${2:-http://localhost:8090}"
SINK_URL="${SINK_URL%/}"
API="$BASE_URL/api/v1"
# DEV ONLY defaults, same as smoke-test.sh and docker-compose.yml.
CONFIG_API_KEY="${HOOKRELAY_API_KEY:-dev-only-api-key-change-me-0123456789}"
CONFIG_ADMIN_KEY="${HOOKRELAY_ADMIN_API_KEY:-dev-only-admin-key-change-me-0123456789}"
# Same fast retries as `make up-all`, so the app restart keeps the dev stack's retry settings.
export HOOKRELAY_RETRY_INITIAL_DELAY="${HOOKRELAY_RETRY_INITIAL_DELAY:-1s}"
export HOOKRELAY_RETRY_MAX_DELAY="${HOOKRELAY_RETRY_MAX_DELAY:-5s}"
export HOOKRELAY_RETRY_JITTER="${HOOKRELAY_RETRY_JITTER:-0}"

for tool in curl jq docker date; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: required tool '$tool' is not installed or not on PATH" >&2
    exit 2
  fi
done

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
STEP="init"
RUN_ID="$(date +%s)-$(od -An -N2 -tx1 /dev/urandom | tr -d ' \n')"
NAME_API="check-$RUN_ID-a"
NAME_ADMIN="check-$RUN_ID-m"
NAME_EXP="check-$RUN_ID-x"
API_ID=""
ADMIN_ID=""
EXP_ID=""
API_KEY=""
ADMIN_KEY=""
EXP_KEY=""
ENDPOINT_ID=""
HTTP_STATUS=""
BODY_FILE="$(mktemp)"
HEADERS_FILE="$(mktemp)"

# redact: never let a full key reach the output.
redact() { sed -E 's/hrk_[A-Za-z0-9_-]{10,}/hrk_<redacted>/g'; }
say() { printf '%s\n' "$*" | redact; }

# revoke_quiet ID -> best-effort revoke with the configuration admin key (idempotent).
revoke_quiet() {
  [ -z "$1" ] || curl -s -o /dev/null -X POST -H "Authorization: Bearer $CONFIG_ADMIN_KEY" \
    "$API/admin/api-keys/$1/revoke" || true
}

cleanup() {
  local rc=$?
  trap - EXIT
  if [ -n "$ENDPOINT_ID" ]; then
    curl -s -o /dev/null -X DELETE -H "Authorization: Bearer $CONFIG_API_KEY" "$API/endpoints/$ENDPOINT_ID" || true
  fi
  revoke_quiet "$ADMIN_ID"
  revoke_quiet "$API_ID"
  revoke_quiet "$EXP_ID"
  rm -f "$BODY_FILE" "$HEADERS_FILE"
  exit "$rc"
}
trap cleanup EXIT

step() {
  STEP="$1"
  say "==> $STEP"
}

fail() {
  say "API KEYS CHECK FAILED at step: $STEP" >&2
  say "  $*" >&2
  if [ -s "$BODY_FILE" ]; then
    say "  last response body: $(head -c 500 "$BODY_FILE")" >&2
  fi
  exit 1
}

# request KEY METHOD URL [curl args...] -> sets HTTP_STATUS, body in $BODY_FILE
request() {
  local key="$1" method="$2" url="$3"
  shift 3
  : >"$BODY_FILE"
  HTTP_STATUS="$(curl -sS -o "$BODY_FILE" -D "$HEADERS_FILE" -w '%{http_code}' \
    -H "Authorization: Bearer $key" -X "$method" "$url" "$@")" || fail "request failed: $method $url"
}

expect_status() {
  [ "$HTTP_STATUS" = "$1" ] || fail "expected HTTP $1 but got $HTTP_STATUS"
}

# create_key NAME ROLE [EXPIRES_AT] -> creates a key with the configuration admin key.
# Sets CREATED_ID and CREATED_KEY; the key is never printed.
create_key() {
  local body
  body="$(jq -nc --arg n "$1" --arg r "$2" --arg d "api-keys-check $RUN_ID" --arg e "${3:-}" \
    '{name: $n, role: $r, description: $d} + (if $e == "" then {} else {expiresAt: $e} end)')"
  request "$CONFIG_ADMIN_KEY" POST "$API/admin/api-keys" -H 'Content-Type: application/json' -d "$body"
  expect_status 201
  grep -qi '^location:.*/api/v1/admin/api-keys/' "$HEADERS_FILE" || fail "no Location header"
  CREATED_ID="$(jq -r '.id // empty' "$BODY_FILE")"
  CREATED_KEY="$(jq -r '.key // empty' "$BODY_FILE")"
  [ -n "$CREATED_ID" ] || fail "create response has no id"
  case "$CREATED_KEY" in hrk_*) ;; *) fail "create response has no hrk_ key" ;; esac
  jq -e --arg n "$1" --arg r "$2" '.state == "ACTIVE" and .name == $n and .role == $r and (.prefix | startswith("hrk_"))' \
    "$BODY_FILE" >/dev/null || fail "unexpected key representation"
}

wait_succeeded() {
  local deadline=$((SECONDS + $3)) st
  while :; do
    request "$1" GET "$API/deliveries/$2"
    expect_status 200
    st="$(jq -r '.status // empty' "$BODY_FILE")"
    [ "$st" != "SUCCEEDED" ] || return 0
    [ "$SECONDS" -lt "$deadline" ] || fail "delivery $2 still '$st' after $3s"
    sleep 1
  done
}

step "0. wait for $BASE_URL/actuator/health to report UP (max 60s)"
deadline=$((SECONDS + 60))
until curl -s --max-time 5 "$BASE_URL/actuator/health" 2>/dev/null | jq -e '.status == "UP"' >/dev/null 2>&1; do
  [ "$SECONDS" -lt "$deadline" ] || fail "application did not become healthy within 60s"
  sleep 2
done

step "1. create an API key ($NAME_API)"
create_key "$NAME_API" API
API_ID="$CREATED_ID"
API_KEY="$CREATED_KEY"
say "  created $NAME_API, prefix $(jq -r '.prefix' "$BODY_FILE")"

step "2. use the new key: endpoint, event delivered, admin API forbidden"
request "$API_KEY" POST "$API/endpoints" -H 'Content-Type: application/json' \
  -d "{\"url\":\"http://webhook-sink:8080/hooks\",\"description\":\"api-keys-check $RUN_ID\",\"eventTypes\":[\"apikeys.check\"]}"
expect_status 201
ENDPOINT_ID="$(jq -r '.id // empty' "$BODY_FILE")"
[ -n "$ENDPOINT_ID" ] || fail "endpoint response has no id"
request "$API_KEY" POST "$API/events" -H 'Content-Type: application/json' \
  -d '{"eventType":"apikeys.check","payload":{"apiKeysCheck":true}}'
expect_status 202
DELIVERY_ID="$(jq -r --arg ep "$ENDPOINT_ID" '[.deliveries[] | select(.endpointId == $ep)][0].id // empty' "$BODY_FILE")"
[ -n "$DELIVERY_ID" ] || fail "no delivery for the endpoint"
wait_succeeded "$API_KEY" "$DELIVERY_ID" 30
request "$API_KEY" GET "$API/admin/api-keys"
expect_status 403

step "3. create an ADMIN key ($NAME_ADMIN) and list keys with it"
create_key "$NAME_ADMIN" ADMIN
ADMIN_ID="$CREATED_ID"
ADMIN_KEY="$CREATED_KEY"
request "$ADMIN_KEY" GET "$API/admin/api-keys?size=100"
expect_status 200
jq -e --arg a "$API_ID" --arg m "$ADMIN_ID" \
  '([.content[].id] | index($a) != null) and ([.content[].id] | index($m) != null)' "$BODY_FILE" >/dev/null \
  || fail "the list does not contain both keys"
jq -e '[.content[] | has("key")] | any | not' "$BODY_FILE" >/dev/null || fail "the list contains a key field"
grep -q 'hrk_[A-Za-z0-9_-]\{43\}' "$BODY_FILE" && fail "the list contains a full key"

step "4. restart the app container: both keys still work, lastUsedAt is set"
docker compose -f "$REPO_DIR/docker-compose.yml" --profile app --profile sink \
  up -d --no-build --wait --force-recreate app >/dev/null 2>&1 || fail "app did not become healthy after the restart"
request "$API_KEY" GET "$API/endpoints"
expect_status 200
request "$ADMIN_KEY" GET "$API/admin/api-keys/$API_ID"
expect_status 200
jq -e '.state == "ACTIVE" and (.lastUsedAt | type == "string")' "$BODY_FILE" >/dev/null \
  || fail "the API key is not ACTIVE with lastUsedAt set after the restart"

step "5. revoke the API key: 200 REVOKED, then 401, revoking again is 200"
request "$ADMIN_KEY" POST "$API/admin/api-keys/$API_ID/revoke"
expect_status 200
jq -e '.state == "REVOKED" and (.revokedAt | type == "string") and .revokedBy == $by' \
  --arg by "$NAME_ADMIN" "$BODY_FILE" >/dev/null || fail "unexpected revoked representation"
request "$API_KEY" GET "$API/endpoints"
expect_status 401
request "$ADMIN_KEY" POST "$API/admin/api-keys/$API_ID/revoke"
expect_status 200
jq -e '.state == "REVOKED"' "$BODY_FILE" >/dev/null || fail "second revoke did not return REVOKED"

step "6. expiry: a key expiring in 5s works, then gets 401"
EXPIRES_AT="$(date -u -d '+5 seconds' +%Y-%m-%dT%H:%M:%SZ)"
create_key "$NAME_EXP" API "$EXPIRES_AT"
EXP_ID="$CREATED_ID"
EXP_KEY="$CREATED_KEY"
request "$EXP_KEY" GET "$API/endpoints"
expect_status 200
sleep 7
request "$EXP_KEY" GET "$API/endpoints"
expect_status 401

# Creates ran with the configuration admin key (actor "admin"); step 5 revoked with this run's
# database admin key, so that entry's actor is the database key's name.
step "7. audit: api_key.create (actor admin) and api_key.revoke (actor $NAME_ADMIN) for this run's keys"
for triple in "api_key.create:$API_ID:admin" "api_key.create:$ADMIN_ID:admin" \
  "api_key.create:$EXP_ID:admin" "api_key.revoke:$API_ID:$NAME_ADMIN"; do
  action="${triple%%:*}"
  rest="${triple#*:}"
  id="${rest%%:*}"
  actor="${rest#*:}"
  request "$CONFIG_ADMIN_KEY" GET "$API/admin/audit?action=$action&targetId=$id"
  expect_status 200
  jq -e --arg a "$action" --arg id "$id" --arg actor "$actor" \
    '[.content[] | select(.action == $a and .targetType == "api_key" and .targetId == $id and .actor == $actor)] | length == 1' \
    "$BODY_FILE" >/dev/null || fail "audit has no single '$action' entry for key $id with actor $actor"
  grep -q 'hrk_' "$BODY_FILE" && fail "an audit entry contains key material"
done
step "8. metrics: hookrelay_api_keys{state=\"active\"} is present"
request "$CONFIG_API_KEY" GET "$BASE_URL/actuator/prometheus"
if [ "$HTTP_STATUS" != "200" ]; then
  echo "  skipped: /actuator/prometheus returned HTTP $HTTP_STATUS"
else
  deadline=$((SECONDS + 40))
  until grep -q '^hookrelay_api_keys{[^}]*state="active"' "$BODY_FILE"; do
    [ "$SECONDS" -lt "$deadline" ] || fail "hookrelay_api_keys{state=\"active\"} is missing"
    sleep 5
    request "$CONFIG_API_KEY" GET "$BASE_URL/actuator/prometheus"
  done
fi

step "9. clean up: delete the endpoint, revoke this run's active keys"
request "$CONFIG_API_KEY" DELETE "$API/endpoints/$ENDPOINT_ID"
expect_status 204
ENDPOINT_ID=""
request "$CONFIG_ADMIN_KEY" POST "$API/admin/api-keys/$ADMIN_ID/revoke"
expect_status 200
request "$CONFIG_ADMIN_KEY" POST "$API/admin/api-keys/$EXP_ID/revoke"
expect_status 200
request "$ADMIN_KEY" GET "$API/admin/api-keys"
expect_status 401

echo "API KEYS CHECK PASSED"
