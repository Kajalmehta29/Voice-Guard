#!/usr/bin/env bash
set -euo pipefail

START_TS=$(date +%s)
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
echo "==> [VoiceGuard E2E] Starting PostgreSQL, Redis, and VoiceGuard unified app..."
"${COMPOSE[@]}" up -d --build postgres redis voiceguard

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

BOOT_ELAPSED=$(( $(date +%s) - START_TS ))
echo "==> [VoiceGuard E2E] Service healthy in ${BOOT_ELAPSED}s. Running E2E functional verification..."
python3 tests/e2e/verify_e2e.py --base-url http://localhost:8080

echo "==> [VoiceGuard E2E] Running 24-call held-out BFSI evaluation suite against live container..."
python3 tests/eval/run_eval.py \
  --base-url http://localhost:8080 \
  --dataset datasets/eval/bfsi-heldout-eval.json \
  --output tests/eval/live-eval-report.json

TOTAL_ELAPSED=$(( $(date +%s) - START_TS ))
echo "==> [VoiceGuard E2E] ALL CHECKS PASSED in ${TOTAL_ELAPSED}s (budget: 180s)"
echo "==> Open pastel UI at: http://localhost:8080"

if [ "$TOTAL_ELAPSED" -gt 180 ]; then
  echo "WARNING: Elapsed time (${TOTAL_ELAPSED}s) exceeded 180s target." >&2
  exit 1
fi
