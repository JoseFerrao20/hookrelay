#!/usr/bin/env bash
# Checks a built hookrelay image: size limit, jlink module list, and startup
# against the compose Postgres and RabbitMQ (run `make up` first).
#
# Usage: scripts/image-check.sh
# Env:   IMAGE (default hookrelay:local), MAX_SIZE_MB (200), READY_TIMEOUT (90),
#        HOST_PORT (18080), plus DB_* / RABBITMQ_* as in docker-compose.yml.
set -euo pipefail

IMAGE="${IMAGE:-hookrelay:local}"
MAX_SIZE_MB="${MAX_SIZE_MB:-200}"
READY_TIMEOUT="${READY_TIMEOUT:-90}"
HOST_PORT="${HOST_PORT:-18080}"
NAME="hookrelay-image-check-$$"

# Resolve the compose network so the container can reach postgres and rabbitmq.
PROJECT="$(docker compose config --format json 2>/dev/null | sed -n 's/^  "name": "\(.*\)",\{0,1\}$/\1/p' | head -n1 || true)"
NETWORK="${NETWORK:-${PROJECT:-hookrelay}_default}"

# shellcheck disable=SC2329 # invoked via trap
cleanup() {
  docker rm -f "$NAME" >/dev/null 2>&1 || true
}
trap cleanup EXIT

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

docker image inspect "$IMAGE" >/dev/null 2>&1 || fail "image $IMAGE not found (build it: docker compose build app)"
docker network inspect "$NETWORK" >/dev/null 2>&1 || fail "network $NETWORK not found (run: make up)"

# 1. Size: sum of the uncompressed layer sizes. `docker image inspect .Size` is
# inflated by the containerd snapshotter accounting, so it is not used.
SIZE_BYTES="$(docker history --human=false --format '{{.Size}}' "$IMAGE" | awk '{s+=$1} END {print s+0}')"
SIZE_MB=$((SIZE_BYTES / 1000000))
echo "== Size: ${SIZE_MB} MB (limit ${MAX_SIZE_MB} MB)"
[ "$SIZE_MB" -le "$MAX_SIZE_MB" ] || fail "image is ${SIZE_MB} MB, limit is ${MAX_SIZE_MB} MB"

# 2. Modules of the bundled JRE.
echo "== Modules in /opt/jre"
docker run --rm --entrypoint /opt/jre/bin/java "$IMAGE" --list-modules | sort
echo "== Module count: $(docker run --rm --entrypoint /opt/jre/bin/java "$IMAGE" --list-modules | wc -l)"

# 3. Startup and readiness.
echo "== Starting $IMAGE on network $NETWORK"
docker run -d --name "$NAME" --network "$NETWORK" -p "127.0.0.1:${HOST_PORT}:8080" \
  -e SERVER_PORT=8080 \
  -e DB_HOST=postgres -e DB_PORT=5432 \
  -e DB_NAME="${DB_NAME:-hookrelay}" -e DB_USER="${DB_USER:-hookrelay}" -e DB_PASSWORD="${DB_PASSWORD:-hookrelay}" \
  -e RABBITMQ_HOST=rabbitmq -e RABBITMQ_PORT=5672 \
  -e RABBITMQ_USER="${RABBITMQ_USER:-hookrelay}" -e RABBITMQ_PASSWORD="${RABBITMQ_PASSWORD:-hookrelay}" \
  -e RABBITMQ_VHOST="${RABBITMQ_VHOST:-/}" \
  -e HOOKRELAY_SECURITY_API_KEYS="${HOOKRELAY_SECURITY_API_KEYS:-dev:dev-only-api-key-change-me-0123456789}" \
  -e HOOKRELAY_SECURITY_ADMIN_API_KEYS="${HOOKRELAY_SECURITY_ADMIN_API_KEYS:-admin:dev-only-admin-key-change-me-0123456789}" \
  -e HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEY="${HOOKRELAY_SECURITY_SECRET_ENCRYPTION_KEY:-UdKWZ1MTu1xNwgT2kj0IUXRMinovUAlOyKXwtMmuoGM=}" \
  "$IMAGE" >/dev/null

URL="http://127.0.0.1:${HOST_PORT}/actuator/health/readiness"
deadline=$((SECONDS + READY_TIMEOUT))
while [ "$SECONDS" -lt "$deadline" ]; do
  if [ "$(docker inspect -f '{{.State.Running}}' "$NAME" 2>/dev/null)" != "true" ]; then
    docker logs --tail 50 "$NAME" >&2 || true
    fail "container exited before becoming ready"
  fi
  body="$(curl -s --max-time 3 "$URL" || true)"
  if printf '%s' "$body" | grep -q '"status":"UP"'; then
    echo "== Readiness UP after $((SECONDS - deadline + READY_TIMEOUT)) s"
    echo "OK: $IMAGE passed (${SIZE_MB} MB)"
    exit 0
  fi
  sleep 2
done

docker logs --tail 50 "$NAME" >&2 || true
fail "readiness not UP within ${READY_TIMEOUT} s"
