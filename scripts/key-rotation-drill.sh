#!/usr/bin/env bash
# End-to-end encryption key rotation drill against the local compose stack (docs/contracts/E9.md §4.2).
# Needs the full stack (make up-all). Restarts only the app container between phases.
# Usage: scripts/key-rotation-drill.sh [BASE_URL] [SINK_URL]
#   defaults: http://localhost:8080 http://localhost:8090
# Env: HOOKRELAY_API_KEY, HOOKRELAY_ADMIN_API_KEY (same dev-only defaults as smoke-test.sh)
# The drill key is generated at run time and never printed. If the script is killed hard (SIGKILL)
# the database may hold values under the lost drill key: run `make clean && make up-all`.
set -euo pipefail

BASE_URL="${1:-http://localhost:8080}"
BASE_URL="${BASE_URL%/}"
SINK_URL="${2:-http://localhost:8090}"
SINK_URL="${SINK_URL%/}"
API="$BASE_URL/api/v1"
API_KEY="${HOOKRELAY_API_KEY:-dev-only-api-key-change-me-0123456789}"
ADMIN_API_KEY="${HOOKRELAY_ADMIN_API_KEY:-dev-only-admin-key-change-me-0123456789}"
DRILL_KEY_ID="drill-2"
# Same fast retries as `make up-all`, so every app restart keeps the dev stack's retry settings.
export HOOKRELAY_RETRY_INITIAL_DELAY="${HOOKRELAY_RETRY_INITIAL_DELAY:-1s}"
export HOOKRELAY_RETRY_MAX_DELAY="${HOOKRELAY_RETRY_MAX_DELAY:-5s}"
export HOOKRELAY_RETRY_JITTER="${HOOKRELAY_RETRY_JITTER:-0}"

for tool in curl jq openssl docker; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: required tool '$tool' is not installed or not on PATH" >&2
    exit 2
  fi
done

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
STEP="init"
DRILL_KEY="$(openssl rand -base64 32)"
KEYS_ENTRY="$DRILL_KEY_ID:$DRILL_KEY"
KEY_IN_USE=0
ENDPOINT_A=""
ENDPOINT_B=""
SECRET_A=""
SECRET_B=""
HTTP_STATUS=""
WORK_DIR="$(mktemp -d)"
BODY_FILE="$WORK_DIR/body"
# Compose override that removes the legacy key from the app environment (an empty value would
# fall back to the dev default in docker-compose.yml).
cat >"$WORK_DIR/no-legacy-key.yml" <<'YML'
services:
  app:
    environment:
      HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEY: !reset null
YML

step() {
  STEP="$1"
  echo "==> $STEP"
}

fail() {
  echo "KEY ROTATION DRILL FAILED at step: $STEP" >&2
  echo "  $*" >&2
  if [ -s "$BODY_FILE" ]; then
    echo "  last response body: $(head -c 500 "$BODY_FILE")" >&2
  fi
  exit 1
}

# request AUTH_KEY METHOD URL [curl args...] -> sets HTTP_STATUS, body in $BODY_FILE
request_as() {
  local key="$1" method="$2" url="$3"
  shift 3
  : >"$BODY_FILE"
  HTTP_STATUS="$(curl -sS -o "$BODY_FILE" -w '%{http_code}' \
    -H "Authorization: Bearer $key" -X "$method" "$url" "$@")" || fail "request failed: $method $url"
}
request() { local m="$1" u="$2"; shift 2; request_as "$API_KEY" "$m" "$u" "$@"; }
admin() { local m="$1" u="$2"; shift 2; request_as "$ADMIN_API_KEY" "$m" "$u" "$@"; }

expect_status() {
  [ "$HTTP_STATUS" = "$1" ] || fail "expected HTTP $1 but got $HTTP_STATUS"
}

# app_up LEGACY(yes|no) KEYS PRIMARY_KEY_ID -> recreate only the app container with that configuration
# and wait until it is healthy. Returns non-zero when it does not become healthy.
app_up() {
  local legacy="$1" keys="$2" primary="$3"
  local -a files=(-f "$REPO_DIR/docker-compose.yml")
  [ "$legacy" = "yes" ] || files+=(-f "$WORK_DIR/no-legacy-key.yml")
  HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEYS="$keys" \
    HOOKRELAY_SECURITY_SECRET_ENCRYPTION_PRIMARY_KEY_ID="$primary" \
    docker compose "${files[@]}" --profile app --profile sink up -d --no-build --wait app >/dev/null 2>&1
}

app_logs() {
  docker compose -f "$REPO_DIR/docker-compose.yml" --profile app --profile sink logs --no-color app 2>&1
}

wait_health() {
  local deadline=$((SECONDS + 60))
  until curl -s --max-time 5 "$BASE_URL/actuator/health" 2>/dev/null | jq -e '.status == "UP"' >/dev/null 2>&1; do
    [ "$SECONDS" -lt "$deadline" ] || fail "application did not become healthy within 60s"
    sleep 2
  done
}

# Restart helpers for the configurations used by the drill.
cfg_default() { app_up yes "" ""; }
cfg_phase1() { app_up yes "$KEYS_ENTRY" ""; }
cfg_phase2() { app_up yes "$KEYS_ENTRY" "$DRILL_KEY_ID"; }
cfg_retired() { app_up no "$KEYS_ENTRY" "$DRILL_KEY_ID"; }
cfg_rollback() { app_up yes "$KEYS_ENTRY" "v1"; }

# reencrypt_until_done -> POST reencrypt until pendingReencryption is 0 (max 5 runs)
reencrypt_until_done() {
  for _ in 1 2 3 4 5; do
    admin POST "$API/admin/encryption/reencrypt"
    expect_status 200
    jq -e '.failed == 0' "$BODY_FILE" >/dev/null || fail "re-encryption reported failed values"
    if jq -e '.pendingReencryption == 0' "$BODY_FILE" >/dev/null; then
      return 0
    fi
  done
  fail "pendingReencryption is still above 0 after 5 re-encrypt runs"
}

delete_drill_endpoints() {
  local id
  for id in "$ENDPOINT_A" "$ENDPOINT_B"; do
    [ -z "$id" ] || curl -s -o /dev/null -H "Authorization: Bearer $API_KEY" -X DELETE "$API/endpoints/$id" || true
  done
  ENDPOINT_A=""
  ENDPOINT_B=""
}

# On failure: bring every stored value back under the legacy key (rollback path), delete the drill
# endpoints and restore the default configuration, so the stack is left as it was.
cleanup() {
  local rc=$?
  trap - EXIT
  set +e
  if [ "$rc" -ne 0 ]; then
    echo "drill failed: restoring the default app configuration" >&2
    if [ "$KEY_IN_USE" = "1" ]; then
      if cfg_rollback; then
        for _ in 1 2 3 4 5; do
          curl -s -o "$BODY_FILE" -H "Authorization: Bearer $ADMIN_API_KEY" -X POST "$API/admin/encryption/reencrypt"
          if jq -e '.pendingReencryption == 0' "$BODY_FILE" >/dev/null 2>&1; then break; fi
        done
      fi
    fi
    delete_drill_endpoints
    cfg_default || echo "WARNING: could not restore the default configuration; run: make clean && make up-all" >&2
  fi
  rm -rf "$WORK_DIR"
  exit "$rc"
}
trap cleanup EXIT

# sink_record DELIVERY_ID -> first request the sink recorded for that delivery (compact JSON)
sink_record() {
  local out
  out="$(curl -sS "$SINK_URL/received")" || fail "request failed: GET $SINK_URL/received"
  jq -c --arg id "$1" \
    '[.[] | select((.headers | to_entries | map(select(.key | ascii_downcase == "hookrelay-delivery-id")) | .[0].value) == $id)] | .[0] // empty' \
    <<<"$out"
}

rec_header() {
  jq -r --arg n "$2" '.headers | to_entries | map(select(.key | ascii_downcase == $n)) | .[0].value // empty' <<<"$1"
}

# expected_sig SECRET DELIVERY_ID TIMESTAMP RECORD -> base64(HMAC-SHA256(secret, "<id>.<ts>.<body>"))
expected_sig() {
  local bodyfile="$WORK_DIR/sigbody"
  jq -r '.body_b64' <<<"$4" | openssl base64 -d -A >"$bodyfile"
  { printf '%s.%s.' "$2" "$3"; cat "$bodyfile"; } \
    | openssl dgst -sha256 -hmac "$1" -binary | openssl base64 -A
}

wait_succeeded() {
  local deadline=$((SECONDS + $2)) st
  while :; do
    request GET "$API/deliveries/$1"
    expect_status 200
    st="$(jq -r '.status // empty' "$BODY_FILE")"
    [ "$st" != "SUCCEEDED" ] || return 0
    [ "$SECONDS" -lt "$deadline" ] || fail "delivery $1 still '$st' after $2s"
    sleep 1
  done
}

# verify_signature DELIVERY_ID SECRET -> the sink saw a signature made with SECRET
verify_signature() {
  local rec ts header expected
  rec="$(sink_record "$1")"
  [ -n "$rec" ] || fail "sink has no request for delivery $1"
  ts="$(rec_header "$rec" hookrelay-timestamp)"
  header="$(rec_header "$rec" hookrelay-signature)"
  [ -n "$ts" ] && [ -n "$header" ] || fail "webhook for delivery $1 lacks timestamp or signature header"
  expected="$(expected_sig "$2" "$1" "$ts" "$rec")"
  case " $header " in
    *" v1=$expected "*) ;;
    *) fail "signature of delivery $1 does not verify with the original endpoint secret" ;;
  esac
}

create_endpoint() { # DESCRIPTION -> sets NEW_ID, NEW_SECRET
  request POST "$API/endpoints" -H 'Content-Type: application/json' \
    -d "{\"url\":\"http://webhook-sink:8080/hooks\",\"description\":\"$1\",\"eventTypes\":[\"$EVENT_TYPE\"]}"
  expect_status 201
  NEW_ID="$(jq -r '.id // empty' "$BODY_FILE")"
  NEW_SECRET="$(jq -r '.secret // empty' "$BODY_FILE")"
  [ -n "$NEW_ID" ] && [ -n "$NEW_SECRET" ] || fail "endpoint response has no id or secret"
}

# post_event -> sets EVENT_RESPONSE (body of the 202 response)
post_event() {
  request POST "$API/events" -H 'Content-Type: application/json' \
    -d "{\"eventType\":\"$EVENT_TYPE\",\"payload\":{\"drill\":\"$1\"}}"
  expect_status 202
  EVENT_RESPONSE="$(cat "$BODY_FILE")"
}

delivery_for() { # ENDPOINT_ID -> delivery id from EVENT_RESPONSE
  jq -r --arg ep "$1" '[.deliveries[] | select(.endpointId == $ep)][0].id // empty' <<<"$EVENT_RESPONSE"
}

# Unique per run, so deliveries of leftover endpoints never interfere.
EVENT_TYPE="drill.r$RANDOM$RANDOM"
NEW_ID=""
NEW_SECRET=""
EVENT_RESPONSE=""

step "0. the stack is up and healthy on the default configuration"
wait_health

step "1. baseline: endpoint A, event SUCCEEDED, signature verifies, primary is v1"
create_endpoint "key rotation drill A"
ENDPOINT_A="$NEW_ID"
SECRET_A="$NEW_SECRET"
post_event baseline
DELIVERY="$(delivery_for "$ENDPOINT_A")"
[ -n "$DELIVERY" ] || fail "no delivery for endpoint A"
wait_succeeded "$DELIVERY" 30
verify_signature "$DELIVERY" "$SECRET_A"
admin GET "$API/admin/encryption"
expect_status 200
jq -e '.primaryKeyId == "v1" and ([.storedValues[] | select(.keyId == "v1")][0].count // 0) >= 1' "$BODY_FILE" >/dev/null \
  || fail "expected primary v1 with at least one value stored under v1"

step "2. phase 1 (distribute): restart with the drill key configured, primary unchanged"
KEY_IN_USE=1
cfg_phase1 || fail "app did not become healthy with the drill key added"
wait_health
admin GET "$API/admin/encryption"
expect_status 200
jq -e --arg id "$DRILL_KEY_ID" '.primaryKeyId == "v1" and .configuredKeyIds == [$id, "v1"]' "$BODY_FILE" >/dev/null \
  || fail "expected configuredKeyIds [$DRILL_KEY_ID, v1] with primary v1"

step "3. phase 2 (switch): primary is the drill key, endpoint B is stored under it"
cfg_phase2 || fail "app did not become healthy with the drill key as primary"
wait_health
create_endpoint "key rotation drill B"
ENDPOINT_B="$NEW_ID"
SECRET_B="$NEW_SECRET"
admin GET "$API/admin/encryption"
expect_status 200
jq -e --arg id "$DRILL_KEY_ID" '.primaryKeyId == $id
  and ([.storedValues[] | select(.keyId == $id)][0].count // 0) >= 1
  and ([.storedValues[] | select(.keyId == "v1")][0].count // 0) >= 1' "$BODY_FILE" >/dev/null \
  || fail "expected stored values under both $DRILL_KEY_ID and v1"

step "4. safety check: without the legacy key the app must refuse to start"
if cfg_retired; then
  fail "app became healthy without the legacy key although v1 values are stored"
fi
LOGS="$(app_logs)"
if ! { grep -q "that are not configured" <<<"$LOGS" && grep -Fq "[v1]" <<<"$LOGS"; }; then
  fail "app logs lack the 'key id(s) [v1] that are not configured' startup message"
fi
cfg_phase2 || fail "app did not become healthy again after restoring the phase 2 configuration"
wait_health

step "5. phase 3 (re-encrypt): pending reaches 0, a second call changes nothing"
reencrypt_until_done
admin POST "$API/admin/encryption/reencrypt"
expect_status 200
jq -e '.reencrypted == 0 and .pendingReencryption == 0' "$BODY_FILE" >/dev/null \
  || fail "second re-encrypt call must report reencrypted 0 and pendingReencryption 0"

step "6. phase 4 (retire): only the drill key, events to A and B verify with the original secrets"
cfg_retired || fail "app did not become healthy with only the drill key"
wait_health
post_event retired
DELIVERY_A="$(delivery_for "$ENDPOINT_A")"
DELIVERY_B="$(delivery_for "$ENDPOINT_B")"
[ -n "$DELIVERY_A" ] && [ -n "$DELIVERY_B" ] || fail "event did not create deliveries for both endpoints"
wait_succeeded "$DELIVERY_A" 30
wait_succeeded "$DELIVERY_B" 30
verify_signature "$DELIVERY_A" "$SECRET_A"
verify_signature "$DELIVERY_B" "$SECRET_B"

step "7. rollback path and cleanup: back to v1 as primary, delete drill endpoints, default config"
cfg_rollback || fail "app did not become healthy with both keys and primary v1"
wait_health
reencrypt_until_done
delete_drill_endpoints
KEY_IN_USE=0
cfg_default || fail "app did not become healthy with the default configuration"
wait_health
admin GET "$API/admin/encryption"
expect_status 200
jq -e '.primaryKeyId == "v1" and .pendingReencryption == 0' "$BODY_FILE" >/dev/null \
  || fail "default configuration should report primary v1 and nothing pending"

echo "KEY ROTATION DRILL PASSED"
