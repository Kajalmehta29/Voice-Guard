# VoiceGuard Benchmark Suite & Empirical Configuration

This directory contains the Dockerized `grafana/k6:0.55.0` load tests and machine-readable benchmark summaries produced by `./scripts/run-benchmarks.sh` (`make bench`).

## 1. Test Environment & Runtime Configuration

All benchmark numbers reported in [README.md](../../README.md) and [SUBMISSION.md](../../SUBMISSION.md) were measured on the following actual configuration (captured automatically in `results/server-latency-snapshot.json`):

| Parameter | Measured Value |
|---|---|
| **Operating System & Architecture** | `macOS-26.5.2-arm64` (Apple Silicon) |
| **Host CPU** | Apple M2, 8 logical CPU cores |
| **Host RAM** | 8 GiB (`8,589,934,592` bytes) |
| **Docker Engine & Resource Limit** | Docker Server `29.6.2`, 8 CPUs allocated, **3.826 GiB** (`4,108,632,064` bytes) memory limit |
| **JVM Runtime & Flags** | `eclipse-temurin:21.0.6_7-jre-alpine` (`@sha256:4e9ab6...`), `-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0` |
| **Active Audit Workers** | 1 worker container (`voiceguard-app`), `outbox-poll-ms=250`, `outbox-batch-size=100`, `worker-poll-ms=150`, `worker-batch-size=25`, `max-attempts=3`, `lease-renew-interval-ms=10000`, `claim-idle-ms=60000` |
| **PostgreSQL & HikariCP Pool** | `postgres:16.8-alpine` (`@sha256:3b057e...`), HikariCP `maximum-pool-size=20`, `minimum-idle=5`, `connection-timeout=10000ms` |
| **Redis Configuration** | `redis:7.4.2-alpine` (`@sha256:02419d...`), `--appendonly yes --save 60 1`, client timeout `5s`, stream `voiceguard:audit:stream`, consumer group `voiceguard-audit-workers` |
| **LLM Evaluation Provider** | `local-simulation` (`voiceguard-semantic-frame-v2`, offline deterministic + compositional semantic frames; live external LLM network latency is **not measured** in offline k6 runs and is documented separately as ~500–2,500 ms/call async) |
| **Load Generator** | `grafana/k6:0.55.0` (`@sha256:b24f41...`) running inside Compose network (`http://voiceguard:8080`) |

## 2. Workloads & Concurrency

1. **Benchmark 1 — Dynamic Ramping HTTP Ingestion (`ingestion-bench.js`)**:
   - Executor: `ramping-arrival-rate`, `20 -> 60 -> 80 -> 20 RPS` across 3 stages (`8s`, `10s`, `7s`; **25s total**), `preAllocatedVUs=25`, `maxVUs=90` (peaked at 8 active VUs / 25 allocated).
   - Calls processed: **1,369 calls** (`54.84 RPS` avg / `80 RPS` target peak; ~69× the 100k/day average of `1.16 calls/sec`), `0.00%` error rate (`1,369/1,369` HTTP `202 Accepted`).
2. **Benchmark 2 — End-to-End Pipeline Drain (`e2e-pipeline-bench.js`)**:
   - Workload: **120 calls** submitted via `http.batch` in chunks of **20 concurrent HTTP requests**, followed by polling until all 120 calls reach `COMPLETED` in PostgreSQL.
   - Calls processed: **120 calls** (`100%` completed, `0` pending, `0` DLQ, `0` failed), total wall-clock drain **`2,179 ms`** (`55.07 calls/sec`).

## 3. Separated Four-Stage Latency Breakdown

| Latency Stage | Measurement Source | Benchmark 1 / Full Window (`1,489` calls) | Benchmark 2 E2E Burst (`120` calls, 20 concurrent) |
|---|---|---|---|
| **1. HTTP Ingestion Latency** | k6 client `http_req_duration` / `burst_http_ingest_ms` (`POST /api/v1/calls`) | avg `16.11 ms`, p50 `7.27 ms`, p90 `29.13 ms`, **p95 `62.77 ms`**, max `287.13 ms` (`1,369` reqs) | avg `20.09 ms`, p50 `15.87 ms`, p90 `39.62 ms`, **p95 `49.36 ms`**, p99 `73.32 ms` |
| **2. Queue Wait Time** | PostgreSQL `audit_calls.processing_started_at - ingested_at` | avg `872.96 ms`, **p50 `998.68 ms`**, **p95 `1,406.78 ms`**, **p99 `1,655.95 ms`** | avg `1,069.45 ms`, **p50 `1,058.34 ms`**, **p95 `1,673.47 ms`**, **p99 `1,681.90 ms`** |
| **3. Audit Processing Latency** | PostgreSQL `audit_executions.total_latency_ms` (and `ai_latency_ms`) | avg `2.46 ms`, **p50 `2.0 ms`**, **p95 `6.0 ms`**, **p99 `11.0 ms`** (AI: avg `1.01 ms`, p95 `1.0 ms`) | avg `1.89 ms`, **p50 `1.0 ms`**, **p95 `4.0 ms`**, **p99 `7.81 ms`** (AI: avg `1.03 ms`, p95 `1.0 ms`) |
| **4. End-to-End Call Completion** | PostgreSQL `audit_calls.completed_at - ingested_at` | avg `879.68 ms`, **p50 `1,005.53 ms`**, **p95 `1,412.34 ms`**, **p99 `1,659.12 ms`** | avg `1,074.78 ms`, **p50 `1,061.44 ms`**, **p95 `1,676.03 ms`**, **p99 `1,689.29 ms`** |

*Note on cold-JIT warm-up:* On an immediately cold JVM immediately after container start, an initial 80 RPS ramp produced `p95=354.84 ms` (26 dropped k6 iterations, `0.00%` HTTP failures); once JIT-warmed, the same workload sustained `54.84 RPS` avg with `0` dropped iterations and `p95=62.77 ms`.

## 4. Container Resource Snapshot (`docker stats --no-stream`)

- `voiceguard-app`: `536.6 MiB / 3.826 GiB` (`13.70%` mem), `12.93%–26.92%` CPU during/immediately after burst
- `voiceguard-postgres`: `111.1 MiB / 3.826 GiB` (`2.83%` mem), `0.39%–0.87%` CPU
- `voiceguard-redis`: `10.32 MiB / 3.826 GiB` (`0.26%` mem), `0.86%–1.57%` CPU

## 5. Preserved Raw Machine-Readable Summaries

- `tests/load/results/ingestion-summary.json` — Raw k6 `--summary-export` output from Benchmark 1.
- `tests/load/results/e2e-summary.json` — Raw k6 `--summary-export` output from Benchmark 2.
- `tests/load/results/server-latency-snapshot.json` — Server-side PostgreSQL percentile latencies (`queueWait`, `auditProcessing`, `endToEndCompletion`), queue depth, worker heartbeats, container resource usage, and hardware/config metadata.
