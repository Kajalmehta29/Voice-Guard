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

RESULTS_DIR="tests/load/results"
mkdir -p "$RESULTS_DIR"

echo "==> [Benchmark] Ensuring VoiceGuard stack is up and healthy..."
"${COMPOSE[@]}" up -d postgres redis voiceguard

READY=0
for i in $(seq 1 40); do
  if curl -fsS http://localhost:8080/actuator/health 2>/dev/null | grep -q '"status":"UP"'; then
    READY=1
    break
  fi
  sleep 2
done

if [ "$READY" -ne 1 ]; then
  echo "ERROR: VoiceGuard did not become healthy before benchmarks." >&2
  exit 1
fi

RUN_ID="$(date +%s)"
BENCH_START_ISO="$(python3 -c 'from datetime import datetime, timezone; print(datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"))')"

echo "==> [Benchmark 1/2] Running Dockerized k6 Dynamic Ramping HTTP Ingestion (20->60->80->20 RPS x 25s)..."
"${COMPOSE[@]}" --profile benchmark run --rm \
  -e BASE_URL=http://voiceguard:8080 \
  -e RUN_ID="${RUN_ID}" \
  k6 run --summary-export=/results/ingestion-summary.json /scripts/ingestion-bench.js

echo "==> [Benchmark] Waiting 10s for ingestion spike backlog to drain before E2E burst..."
sleep 10

E2E_START_ISO="$(python3 -c 'from datetime import datetime, timezone; print(datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"))')"

echo "==> [Benchmark 2/2] Running Dockerized k6 E2E Pipeline Drain Burst (120 calls, 20 concurrent/batch)..."
"${COMPOSE[@]}" --profile benchmark run --rm \
  -e BASE_URL=http://voiceguard:8080 \
  -e BURST_SIZE=120 \
  -e RUN_ID="${RUN_ID}" \
  k6 run --summary-export=/results/e2e-summary.json /scripts/e2e-pipeline-bench.js

echo "==> [Benchmark] Capturing server-side stage-separated latency & container resource snapshots..."
ADMIN_USER="${VOICEGUARD_SEED_ADMIN_USERNAME:-admin@voiceguard.local}"
ADMIN_PASS="${VOICEGUARD_SEED_ADMIN_PASSWORD:-VgAdmin!2026#Sec9}"

python3 - "$ADMIN_USER" "$ADMIN_PASS" "$BENCH_START_ISO" "$E2E_START_ISO" "$RESULTS_DIR" <<'PY'
import json, os, platform, subprocess, sys, urllib.parse, urllib.request
from datetime import datetime, timezone

admin_user, admin_pass, bench_start, e2e_start, results_dir = sys.argv[1:6]
base = "http://localhost:8080"

def req_json(path, method="GET", body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    with urllib.request.urlopen(r, timeout=15) as resp:
        return json.loads(resp.read().decode("utf-8"))

token = req_json("/api/v1/auth/login", "POST", {"username": admin_user, "password": admin_pass})["accessToken"]
latency_full_bench = req_json(f"/api/v1/monitoring/latency?since={urllib.parse.quote(bench_start)}", token=token)
latency_e2e_burst = req_json(f"/api/v1/monitoring/latency?since={urllib.parse.quote(e2e_start)}", token=token)
queue_snapshot = req_json("/api/v1/monitoring/queue", token=token)
workers_snapshot = req_json("/api/v1/monitoring/workers", token=token)

def run_cmd(cmd):
    try:
        return subprocess.check_output(cmd, text=True, stderr=subprocess.DEVNULL).strip()
    except Exception:
        return "not measured"

stats_raw = run_cmd([
    "docker", "stats", "--no-stream",
    "--format", "{{.Name}}|{{.CPUPerc}}|{{.MemUsage}}|{{.MemPerc}}",
    "voiceguard-app", "voiceguard-postgres", "voiceguard-redis",
])
container_stats = []
for line in stats_raw.splitlines():
    parts = line.split("|")
    if len(parts) == 4:
        container_stats.append({
            "container": parts[0],
            "cpuPercent": parts[1],
            "memUsage": parts[2],
            "memPercent": parts[3],
        })

host_cpu_brand = run_cmd(["sysctl", "-n", "machdep.cpu.brand_string"]) if platform.system() == "Darwin" else platform.processor()
host_mem_bytes = run_cmd(["sysctl", "-n", "hw.memsize"]) if platform.system() == "Darwin" else "not measured"
docker_info = run_cmd(["docker", "info", "--format", "CPUs={{.NCPU}} TotalMemBytes={{.MemTotal}} ServerVersion={{.ServerVersion}}"])

snapshot = {
    "capturedAt": datetime.now(timezone.utc).isoformat().replace("+00:00", "Z"),
    "benchmarkWindowStart": bench_start,
    "e2eBurstWindowStart": e2e_start,
    "environment": {
        "os": platform.platform(),
        "machine": platform.machine(),
        "cpuModel": host_cpu_brand,
        "logicalCpuCores": os.cpu_count(),
        "hostRamBytes": int(host_mem_bytes) if str(host_mem_bytes).isdigit() else host_mem_bytes,
        "dockerDaemon": docker_info,
        "jvmFlags": "-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 (eclipse-temurin:21.0.6_7-jre-alpine)",
        "activeWorkerInstances": sum(1 for w in workers_snapshot if not w.get("stale", False)),
        "historicalWorkerRows": len(workers_snapshot),
        "workerConfig": {
            "outboxPollMs": int(os.getenv("VOICEGUARD_OUTBOX_POLL_MS", "250")),
            "outboxBatchSize": int(os.getenv("VOICEGUARD_OUTBOX_BATCH_SIZE", "100")),
            "workerPollMs": int(os.getenv("VOICEGUARD_WORKER_POLL_MS", "150")),
            "workerBatchSize": int(os.getenv("VOICEGUARD_WORKER_BATCH_SIZE", "25")),
            "maxAttempts": 3,
            "leaseRenewIntervalMs": 10000,
            "claimIdleMs": 60000,
        },
        "dbConnectionPool": {
            "pool": "HikariCP",
            "maximumPoolSize": int(os.getenv("DB_POOL_MAX_SIZE", "20")),
            "minimumIdle": int(os.getenv("DB_POOL_MIN_IDLE", "5")),
            "connectionTimeoutMs": 10000,
        },
        "redisConfig": {
            "image": "redis:7.4.2-alpine",
            "persistence": "--appendonly yes --save 60 1",
            "clientTimeout": "5s",
            "streamKey": queue_snapshot.get("streamKey"),
            "consumerGroup": queue_snapshot.get("consumerGroup"),
        },
        "llmProvider": os.getenv("VOICEGUARD_LLM_PROVIDER", "local-simulation"),
    },
    "containerStats": container_stats,
    "fullBenchmarkWindowLatency": latency_full_bench,
    "e2eBurstWindowLatency": latency_e2e_burst,
    "queueSnapshotAfterBenchmark": queue_snapshot,
    "workersSnapshot": workers_snapshot,
}

out_path = os.path.join(results_dir, "server-latency-snapshot.json")
with open(out_path, "w", encoding="utf-8") as f:
    json.dump(snapshot, f, indent=2)
print(f"Saved machine-readable server latency & environment snapshot to {out_path}")
PY

echo "==> [Benchmark] Live container CPU & memory snapshot:"
docker stats --no-stream voiceguard-app voiceguard-postgres voiceguard-redis
echo "==> [Benchmark] Raw machine-readable summaries saved under ${RESULTS_DIR}/"
