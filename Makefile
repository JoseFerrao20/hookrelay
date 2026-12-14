.PHONY: up down logs ps app clean run smoke build format up-all down-all up-obs down-obs

run:
	./gradlew bootRun

# Needs the app running (make up && make run, or make app).
smoke:
	./scripts/smoke-test.sh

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
