.PHONY: loadtest up down logs ps app clean run smoke build format up-all down-all up-obs down-obs image-check key-rotation-drill api-keys-check help

help:
	@echo "Targets:"
	@echo "  up / down / logs / ps    postgres and rabbitmq"
	@echo "  up-all / down-all        full stack (app, sink) with fast retries"
	@echo "  up-obs / down-obs        full stack plus Prometheus, Grafana, Jaeger"
	@echo "  smoke                    end-to-end smoke test (needs make up-all)"
	@echo "  key-rotation-drill       encryption key rotation drill (needs make up-all)"
	@echo "  api-keys-check           database API keys end-to-end check (needs make up-all)"
	@echo "  loadtest                 k6 ingest load test"
	@echo "  image-check              size and readiness check of hookrelay:local"
	@echo "  build / format / run     Gradle build, spotless, bootRun"
	@echo "  clean                    remove everything, including volumes"

run:
	./gradlew bootRun

# Needs the app running (make up && make run, or make app).
smoke:
	./scripts/smoke-test.sh

# Full rotation against the running stack (make up-all); restarts only the app container.
key-rotation-drill:
	./scripts/key-rotation-drill.sh

# Database API keys: create, use, restart, revoke, expire, audit, metrics (make up-all first).
api-keys-check:
	./scripts/api-keys-check.sh

build:
	./gradlew build

format:
	./gradlew spotlessApply

up:
	docker compose up -d --wait

down:
	docker compose down

logs:
	docker compose logs -f

ps:
	docker compose ps

app:
	docker compose --profile app up -d --build

# Full stack: postgres, rabbitmq, app and the webhook sink, with fast retries for development.
up-all:
	HOOKRELAY_RETRY_INITIAL_DELAY=1s HOOKRELAY_RETRY_MAX_DELAY=5s HOOKRELAY_RETRY_JITTER=0 \
	docker compose --profile app --profile sink up -d --build --wait

down-all:
	docker compose --profile app --profile sink down -v

# Stops everything, including the app and sink profiles, and drops the named volumes.
clean:
	docker compose --profile app --profile sink --profile observability down -v --remove-orphans

# Full stack plus Prometheus, Grafana and Jaeger, with tracing enabled and fast retries.
up-obs:
	HOOKRELAY_TRACING_ENABLED=true \
	HOOKRELAY_RETRY_INITIAL_DELAY=1s HOOKRELAY_RETRY_MAX_DELAY=5s HOOKRELAY_RETRY_JITTER=0 \
	docker compose --profile app --profile sink --profile observability up -d --build --wait
	@echo "Grafana:    http://localhost:$${GRAFANA_PORT:-3000}  (dashboard: hookrelay - Overview)"
	@echo "Prometheus: http://localhost:$${PROMETHEUS_PORT:-9090}"
	@echo "Jaeger:     http://localhost:$${JAEGER_UI_PORT:-16686}"

down-obs:
	docker compose --profile app --profile sink --profile observability down -v

# k6 ingest load test on the compose network (postgres, rabbitmq, app and sink).
# Recreates the app with the API rate limit raised for the run, then prints a report.
# Usage: make loadtest [RATE=50] [DURATION=60s] [ENDPOINTS=5]
loadtest:
	HOOKRELAY_LIMITS_API_RATE=$${LOADTEST_API_RATE:-100000} HOOKRELAY_LIMITS_API_BURST=$${LOADTEST_API_BURST:-200000} \
	docker compose --profile app --profile sink up -d --wait
	rc=0; docker compose --profile loadtest run --rm k6 || rc=$$?; \
	./loadtest/report.sh; exit $$rc

# Checks hookrelay:local (or $IMAGE): size <= 200 MB, JRE modules, and readiness UP
# against the compose postgres and rabbitmq (run `make up` and build the image first).
image-check:
	./scripts/image-check.sh
