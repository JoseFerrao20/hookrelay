#!/usr/bin/env bash
# Checks the local observability stack started with `make up-obs` (see docs/contracts/E5.md §7).
# Usage: scripts/obs-check.sh
# Env: PROMETHEUS_URL (default http://localhost:9090), GRAFANA_URL (http://localhost:3000),
#      JAEGER_URL (http://localhost:16686), WAIT_SECONDS (default 60).
# Jaeger only lists the service after at least one webhook was delivered (run `make smoke` first).
set -euo pipefail

PROMETHEUS_URL="${PROMETHEUS_URL:-http://localhost:9090}"
GRAFANA_URL="${GRAFANA_URL:-http://localhost:3000}"
JAEGER_URL="${JAEGER_URL:-http://localhost:16686}"
WAIT_SECONDS="${WAIT_SECONDS:-60}"

for tool in curl jq; do
  command -v "$tool" >/dev/null 2>&1 || { echo "ERROR: required tool '$tool' is not installed" >&2; exit 2; }
done

# check DESCRIPTION URL JQ_FILTER: retries until the filter is true or WAIT_SECONDS elapse
check() {
  local desc="$1" url="$2" filter="$3" deadline=$((SECONDS + WAIT_SECONDS))
  until curl -fsS --max-time 5 "$url" 2>/dev/null | jq -e "$filter" >/dev/null 2>&1; do
    if [ "$SECONDS" -ge "$deadline" ]; then
      echo "FAIL: $desc ($url)" >&2
      exit 1
    fi
    sleep 2
  done
  echo "ok: $desc"
}

check "Prometheus target 'hookrelay' is up" "$PROMETHEUS_URL/api/v1/targets" \
  '.data.activeTargets | any(.labels.job == "hookrelay" and .health == "up")'
check "Prometheus loaded the 'hookrelay' rule group" "$PROMETHEUS_URL/api/v1/rules" \
  '.data.groups | any(.name == "hookrelay")'
check "Grafana has dashboard 'hookrelay-overview'" "$GRAFANA_URL/api/dashboards/uid/hookrelay-overview" \
  '.dashboard.uid == "hookrelay-overview"'
check "Jaeger lists service 'hookrelay'" "$JAEGER_URL/api/v3/services" \
  '.services | index("hookrelay") != null'
echo "OBSERVABILITY CHECK PASSED"
