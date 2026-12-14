#!/usr/bin/env bash
# Prints a load-test summary from /actuator/prometheus (see docs/contracts/E7.md section 5.2).
# Usage: loadtest/report.sh
# Env: BASE_URL (default http://localhost:${SERVER_PORT:-8080}), API_KEY (default: the dev key),
#      DRAIN_SECONDS (max wait for the delivery backlog to drain before reporting, default 60).
# Counters are cumulative since the app started; `make loadtest` recreates the app first.
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:${SERVER_PORT:-8080}}"
BASE_URL="${BASE_URL%/}"
# DEV ONLY default, same as the compose default.
API_KEY="${API_KEY:-${HOOKRELAY_API_KEY:-dev-only-api-key-change-me-0123456789}}"
DRAIN_SECONDS="${DRAIN_SECONDS:-60}"

for tool in curl awk; do
  command -v "$tool" >/dev/null 2>&1 || { echo "ERROR: '$tool' is required" >&2; exit 2; }
done

METRICS="$(mktemp)"
trap 'rm -f "$METRICS"' EXIT

scrape() {
  curl -fsS --max-time 10 -H "Authorization: Bearer $API_KEY" "$BASE_URL/actuator/prometheus" >"$METRICS" \
    || { echo "ERROR: could not read $BASE_URL/actuator/prometheus" >&2; exit 1; }
}

# sum_of NAME [LABEL_FRAGMENT] -> sum of the samples of NAME{...} whose labels contain the fragment
sum_of() {
  awk -v name="$1" -v frag="${2:-}" \
    'index($0, name "{") == 1 && (frag == "" || index($0, frag) > 0) { s += $NF } END { printf "%d", s }' "$METRICS"
}

scrape
# Wait (bounded) for the deliveries created by the run to drain, so latencies are complete.
deadline=$((SECONDS + DRAIN_SECONDS))
while [ "$SECONDS" -lt "$deadline" ] && [ "$(sum_of hookrelay_deliveries_backlog)" -gt 0 ]; do
  sleep 2
  scrape
done

# quantile Q -> estimated delivery latency (seconds) from the histogram buckets, linear interpolation
quantile() {
  awk -v q="$1" '
    index($0, "hookrelay_delivery_latency_seconds_bucket{") == 1 {
      match($0, /le="[^"]+"/); le = substr($0, RSTART + 4, RLENGTH - 5)
      n++; bound[n] = (le == "+Inf") ? -1 : le + 0; cum[n] = $NF + 0
    }
    END {
      if (n == 0 || cum[n] == 0) { print "n/a"; exit }
      target = q * cum[n]; prevb = 0; prevc = 0
      for (i = 1; i <= n; i++) {
        if (cum[i] >= target) {
          if (bound[i] < 0) { printf "> %.1f s", prevb; exit }
          span = cum[i] - prevc
          v = (span > 0) ? prevb + (bound[i] - prevb) * (target - prevc) / span : bound[i]
          printf "%.2f s", v; exit
        }
        prevb = bound[i]; prevc = cum[i]
      }
    }' "$METRICS"
}

echo "== hookrelay load test report ($BASE_URL) =="
echo "events ingested:      $(sum_of hookrelay_events_ingested_total 'result="created"') created," \
  "$(sum_of hookrelay_events_ingested_total 'result="replayed"') replayed"
echo "attempts by outcome:"
for outcome in succeeded failed blocked skipped; do
  printf '  %-10s %s\n' "$outcome" "$(sum_of hookrelay_delivery_attempts_total "outcome=\"$outcome\"")"
done
echo "deliveries completed: $(sum_of hookrelay_deliveries_completed_total 'status="succeeded"') succeeded," \
  "$(sum_of hookrelay_deliveries_completed_total 'status="dead"') dead"
echo "delivery latency:     p50 $(quantile 0.5), p95 $(quantile 0.95) (histogram estimate)"
echo "backlog:              $(sum_of hookrelay_deliveries_backlog) deliveries (pending + failed)"
echo "DLQ depth:            $(sum_of hookrelay_queue_messages 'queue="dlq"') messages"
