#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

if docker compose version >/dev/null 2>&1; then
  COMPOSE=(docker compose)
elif command -v docker-compose >/dev/null 2>&1; then
  COMPOSE=(docker-compose)
else
  echo "ERROR: Neither 'docker compose' nor 'docker-compose' is installed." >&2
  exit 1
fi

echo "==> [Benchmark] Ensuring VoiceGuard stack is up and healthy..."
"${COMPOSE[@]}" up -d postgres redis voiceguard

for i in $(seq 1 40); do
  if curl -fsS http://localhost:8080/actuator/health | grep -q '"status":"UP"'; then
    break
  fi
  sleep 2
done

RUN_ID="$(date +%s)"

echo "==> [Benchmark 1/2] Running Dockerized k6 Dynamic Ramping HTTP Ingestion (20->60->80->20 RPS x 25s)..."
"${COMPOSE[@]}" --profile benchmark run --rm \
  -e BASE_URL=http://voiceguard:8080 \
  -e RUN_ID="${RUN_ID}" \
  k6 run /scripts/ingestion-bench.js

echo "==> [Benchmark] Waiting 8s for ingestion spike backlog to drain before E2E burst..."
sleep 8

echo "==> [Benchmark 2/2] Running Dockerized k6 E2E Pipeline Drain Burst (120 calls)..."
"${COMPOSE[@]}" --profile benchmark run --rm \
  -e BASE_URL=http://voiceguard:8080 \
  -e BURST_SIZE=120 \
  -e RUN_ID="${RUN_ID}" \
  k6 run /scripts/e2e-pipeline-bench.js

echo "==> [Benchmark] Capturing live container CPU & memory snapshot..."
docker stats --no-stream voiceguard-app voiceguard-postgres voiceguard-redis
