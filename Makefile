.PHONY: run test bench down clean

# One-command end-to-end build, startup, functional E2E, and 24-call held-out BFSI evaluation (< 3 min)
run:
	./scripts/run-e2e.sh

# Full automated backend suite (94 tests: unit, integration, Flyway schema, 10 invariants, held-out eval) + frontend checks
test:
	./src/backend/mvnw -f src/backend/pom.xml test
	npm --prefix src/frontend run typecheck
	npm --prefix src/frontend run build

# Separated Dockerized grafana/k6 benchmarks (dynamic ramping ingestion spike + E2E pipeline drain + docker stats)
bench:
	./scripts/run-benchmarks.sh

# Stop containers cleanly
down:
	@if docker compose version >/dev/null 2>&1; then docker compose down; else docker-compose down; fi

# Stop containers and remove persisted volumes
clean:
	@if docker compose version >/dev/null 2>&1; then docker compose down -v; else docker-compose down -v; fi
