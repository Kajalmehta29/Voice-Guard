#!/usr/bin/env bash
set -euo pipefail

TOTAL_START_TS=$(date +%s)
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

# Auto-detect Docker Compose CLI ("docker compose" plugin vs standalone "docker-compose")
if docker compose version >/dev/null 2>&1; then
  COMPOSE=(docker compose)
elif command -v docker-compose >/dev/null 2>&1; then
  COMPOSE=(docker-compose)
else
  echo "ERROR: Neither 'docker compose' nor 'docker-compose' is installed." >&2
  exit 1
fi

echo "==> [VoiceGuard E2E] Using compose command: ${COMPOSE[*]}"
echo "==> [VoiceGuard E2E] Building and starting PostgreSQL, Redis, and VoiceGuard unified app..."
"${COMPOSE[@]}" up -d --build postgres redis voiceguard

RUNTIME_START_TS=$(date +%s)
BUILD_ELAPSED=$(( RUNTIME_START_TS - TOTAL_START_TS ))

echo "==> [VoiceGuard E2E] Waiting for http://localhost:8080/actuator/health ..."
READY=0
for i in $(seq 1 60); do
  if curl -fsS http://localhost:8080/actuator/health 2>/dev/null | grep -q '"status":"UP"'; then
    READY=1
    break
  fi
  sleep 2
done

if [ "$READY" -ne 1 ]; then
  echo "ERROR: VoiceGuard did not become healthy within 120 seconds." >&2
  "${COMPOSE[@]}" logs --tail=60 voiceguard
  exit 1
fi

echo "==> [VoiceGuard E2E] Service healthy. Running E2E functional verification..."
python3 tests/e2e/verify_e2e.py --base-url http://localhost:8080

echo "==> [VoiceGuard E2E] Running 24-call held-out BFSI evaluation suite against live container..."
python3 tests/eval/run_eval.py \
  --base-url http://localhost:8080 \
  --dataset datasets/eval/bfsi-heldout-eval.json \
  --output tests/eval/live-eval-report.json

END_TS=$(date +%s)
TOTAL_ELAPSED=$(( END_TS - TOTAL_START_TS ))
RUNTIME_ELAPSED=$(( END_TS - RUNTIME_START_TS ))
echo "==> [VoiceGuard E2E] ALL CHECKS PASSED (build=${BUILD_ELAPSED}s, runtime+E2E=${RUNTIME_ELAPSED}s, total=${TOTAL_ELAPSED}s)"
echo "==> Open pastel Control Room UI at: http://localhost:8080"

if [ "$RUNTIME_ELAPSED" -gt 180 ]; then
  echo "ERROR: Runtime startup + E2E (${RUNTIME_ELAPSED}s) exceeded 180s budget." >&2
  exit 1
fi
