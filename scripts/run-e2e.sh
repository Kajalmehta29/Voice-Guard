#!/usr/bin/env bash
set -euo pipefail

# Start total wall-clock timer immediately at command start.
# Total timing includes Docker image builds, container startup/readiness,
# PostgreSQL initialization + Flyway migrations, app startup, sample ingestion,
# async audit processing, E2E assertions, and the 60-call held-out evaluation.
TOTAL_START_TS=$(date +%s)
LIMIT_SECONDS=180
NO_CACHE="${VOICEGUARD_E2E_NO_CACHE:-0}"

for arg in "$@"; do
  case "$arg" in
    --no-cache)
      NO_CACHE=1
      ;;
    *)
      echo "ERROR: Unknown argument '$arg'. Supported flags: --no-cache" >&2
      exit 1
      ;;
  esac
done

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

BUILD_MODE="warm"
if [ "$NO_CACHE" = "1" ]; then
  BUILD_MODE="clean (--no-cache)"
fi

echo "==> [VoiceGuard E2E] Using compose command: ${COMPOSE[*]} | build_mode=${BUILD_MODE}"
echo "==> [VoiceGuard E2E] Building image and starting PostgreSQL, Redis, and VoiceGuard unified app..."
if [ "$NO_CACHE" = "1" ]; then
  "${COMPOSE[@]}" build --no-cache voiceguard
  "${COMPOSE[@]}" up -d --force-recreate postgres redis voiceguard
else
  "${COMPOSE[@]}" up -d --build postgres redis voiceguard
fi

BUILD_DONE_TS=$(date +%s)
BUILD_AND_START_ELAPSED=$(( BUILD_DONE_TS - TOTAL_START_TS ))

echo "==> [VoiceGuard E2E] Waiting for DB migrations & http://localhost:8080/actuator/health ..."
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

HEALTH_DONE_TS=$(date +%s)
HEALTH_WAIT_ELAPSED=$(( HEALTH_DONE_TS - BUILD_DONE_TS ))

echo "==> [VoiceGuard E2E] Service healthy (${HEALTH_WAIT_ELAPSED}s). Running E2E functional verification..."
./tests/e2e/verify_e2e.py --base-url http://localhost:8080

echo "==> [VoiceGuard E2E] Running 60-call held-out BFSI evaluation suite against live container..."
./tests/eval/run_eval.py \
  --base-url http://localhost:8080 \
  --dataset datasets/eval/bfsi-heldout-eval.json \
  --output tests/eval/live-eval-report.json

END_TS=$(date +%s)
EVAL_ELAPSED=$(( END_TS - HEALTH_DONE_TS ))
RUNTIME_ONLY_ELAPSED=$(( END_TS - BUILD_DONE_TS ))
TOTAL_ELAPSED=$(( END_TS - TOTAL_START_TS ))

echo "==> [VoiceGuard E2E] Stage timings (${BUILD_MODE}):"
echo "    - Docker build + container start : ${BUILD_AND_START_ELAPSED}s"
echo "    - DB init + migrations + health  : ${HEALTH_WAIT_ELAPSED}s"
echo "    - Sample E2E + 60-call eval      : ${EVAL_ELAPSED}s"
echo "    - Runtime + E2E (post-build)     : ${RUNTIME_ONLY_ELAPSED}s"
echo "    - COMPLETE END-TO-END TOTAL      : ${TOTAL_ELAPSED}s (limit: ${LIMIT_SECONDS}s)"
echo "==> Open pastel Control Room UI at: http://localhost:8080"

if [ "$TOTAL_ELAPSED" -gt "$LIMIT_SECONDS" ]; then
  echo "FAIL: Complete E2E execution (${TOTAL_ELAPSED}s) exceeded the ${LIMIT_SECONDS}s three-minute limit." >&2
  exit 1
fi

echo "PASS: Complete E2E execution (${TOTAL_ELAPSED}s) succeeded within the ${LIMIT_SECONDS}s three-minute limit."
