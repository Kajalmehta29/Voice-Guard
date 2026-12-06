# VoiceGuard — AI Voice Agent Safety & Invariant Verification Platform

VoiceGuard is an enterprise auditing platform for autonomous BFSI (Lending & Collections) AI voice agents, built for the **Yubi Engineering Campus Challenge (Problem Statement 4)**. It continuously audits call transcripts against versioned safety and regulatory policies, preserves verbatim speaker-grounded evidence, enforces 10 strict reliability and data-governance invariants, supports immutable human review workflows, and exposes live operational monitoring at a target scale of **100,000 daily calls**.

---

## Architecture Overview

```mermaid
flowchart LR
    GW["Voice Agent Gateway\n(X-API-Key + Idempotency-Key)"] -->|POST /api/v1/calls| API["Spring Boot 3.4.5 API\n(Java 21 · RBAC · Size/Rate Limits)"]
    API -->|Single ACID Tx:\nPII Redaction + Call + Outbox| PG[("PostgreSQL 16.8\nSource of Truth\nTriggers + FKs + Constraints")]
    PG -->|SKIP LOCKED Relay| RELAY["Outbox Relay Service"]
    RELAY -->|XADD at-least-once| REDIS[("Redis 7.4.2 Streams\nConsumer Group + PEL")]
    REDIS -->|XREADGROUP +\nXAUTOCLAIM + Lease Renewal| WORKER["Async Audit Worker\n(Fenced Commit-Before-XACK)"]
    WORKER -->|Stage 1 Always First| DET["Deterministic BFSI Engine\n(Commission + Omission)"]
    WORKER -->|Stage 2 Redacted + Nonce| LLM["LlmEvaluatorPort\n(LocalSim / Gemini / OpenAI)"]
    DET & LLM --> VAL["Strict JSON Schema +\nEvidenceValidator"]
    VAL -->|Idempotent Upsert +\nAudit Execution Snapshot| PG
    UI["React 18 + Vite Pastel UI\n(Served at :8080)"] -->|JWT RBAC| API
```

### Tech Stack
- **Backend**: Java 21 LTS, Spring Boot 3.4.5, Spring Security (stateless JWT + SHA-256 hashed `X-API-Key`), Flyway + Hibernate (`ddl-auto: validate`), PostgreSQL `16.8-alpine`, Redis `7.4.2-alpine` Streams, NetworkNT JSON Schema Validator (Draft 2020-12).
- **Frontend**: React 18.3, TypeScript 5.7, Vite 6.4, Tailwind CSS 3.4, TanStack Query 5, Recharts 2.15, Framer Motion 11 (light pastel enterprise glass UI, `0` npm vulnerabilities).
- **Testing & Benchmarking**: JUnit 5, Mockito, Testcontainers `1.20.6` (real PostgreSQL + Redis), Dockerized `grafana/k6:0.55.0`.

---

## One-Command Quickstart & Verification (< 3 Minutes)

No external LLM API key is required by default (`VOICEGUARD_LLM_PROVIDER=local-simulation`).

```bash
# 1. Start PostgreSQL, Redis, unified VoiceGuard app (API + Worker + UI) & run full E2E + 60-call held-out eval:
make run        # (delegates to ./scripts/run-e2e.sh; enforces total <= 180s)
```

- **Unified Pastel Control Room UI**: `http://localhost:8080`
- **Health Endpoint**: `http://localhost:8080/actuator/health`
- **Verified Complete E2E Timing (includes Docker build + startup + DB init/migrations + sample E2E + 60-call eval)**:
  - **Warm build (`make run`)**: **`85 seconds`** (`62s` build/start + `17s` DB/health + `6s` E2E/eval) — **PASS** (`<= 180s`).
  - **Clean uncached build (`./scripts/run-e2e.sh --no-cache`)**: Measured `285s` prior to `Dockerfile` stage parallelization (`262s` sequential build + `23s` runtime/E2E); parallelized multi-stage `Dockerfile` reduced clean build time to ~`121s` (full uncached E2E re-run deferred).

### Seeded Local-Dev Accounts (docker-compose.yml defaults; `.env.example` uses placeholders only)
| Role | Username | Password | Capabilities |
|---|---|---|---|
| `ADMIN` | `admin@voiceguard.local` | `VgAdmin!2026#Sec9` | Full access: Policy CRUD/versioning, DLQ requeue, raw-transcript retention purge, human reviews, audited `?includeRaw=true` |
| `REVIEWER` | `reviewer@voiceguard.local` | `VgReview!2026#Ops7` | Audited `?includeRaw=true`, immutable human violation reviews, call reprocessing, DLQ view |
| `AUDITOR` | `auditor@voiceguard.local` | `VgAudit!2026#Read4` | Read-only access to redacted transcripts, dashboard analytics, monitoring, audit logs (`403` on `?includeRaw=true` & mutations) |
| `INGESTION_CLIENT` | `X-API-Key` header | `vg_live_bfsi_9f4c2a7e8b1d6035` | `POST /api/v1/calls` and `POST /api/v1/calls/bulk` only |

### Local Development (Optional Split Frontend/Backend)
```bash
# Start Postgres + Redis only
docker compose up -d postgres redis

# Backend (port 8080)
./src/backend/mvnw -f src/backend/pom.xml spring-boot:run

# Frontend dev server (port 5173, proxies /api -> 8080)
npm --prefix src/frontend install && npm --prefix src/frontend run dev
```

### Switching to Live External LLM Providers
Set in `.env` or container environment:
- **Gemini**: `VOICEGUARD_LLM_PROVIDER=gemini`, `VOICEGUARD_GEMINI_API_KEY=<key>`, `VOICEGUARD_GEMINI_MODEL=gemini-2.0-flash`
- **OpenAI-compatible**: `VOICEGUARD_LLM_PROVIDER=openai-compatible`, `VOICEGUARD_OPENAI_BASE_URL=https://api.openai.com/v1`, `VOICEGUARD_OPENAI_API_KEY=<key>`, `VOICEGUARD_OPENAI_MODEL=gpt-4o-mini`

All external LLM prompts transmit **redacted transcript text only** wrapped inside per-request random-nonce `<transcript_data_NONCE>` boundaries.

---

## Running Tests & Benchmarks

```bash
# Full backend suite (94 tests: unit, out-of-sample generalization, integration, Flyway schema, all 10 invariants, 60-call held-out eval) + frontend checks
make test

# Dockerized k6 benchmarks (dynamic ramping HTTP ingestion 20->60->80->20 RPS + E2E pipeline drain + 4-stage latencies + docker stats)
make bench

# Standalone 60-call held-out eval against any live VoiceGuard instance (supports local-simulation, gemini, openai-compatible)
./tests/eval/run_eval.py --base-url http://localhost:8080 --dataset datasets/eval/bfsi-heldout-eval.json
```

---

## Verified Test, Invariant & Accuracy Summary

- **Automated Backend Tests**: **94 / 94 passed** (`0` failures, `0` errors, `0` skipped) using real PostgreSQL `16.8-alpine` and Redis `7.4.2-alpine` Testcontainers (including `OutOfSampleGeneralizationTest` for unseen paraphrases & dynamic custom admin AI policies).
- **All 10 System Invariants** (`src/backend/src/test/java/com/voiceguard/invariants/`):
  1. `DuplicateIngestionInvariantTest` — scoped `202`/`200`/`409` idempotency + 20-thread concurrent race (`1` DB row).
  2. `OutboxDurabilityInvariantTest` — Redis outage outbox recovery + worker crash `XAUTOCLAIM` reclaim.
  3. `CriticalFindingPreservationInvariantTest` — `CRITICAL` deterministic findings preserved across AI timeout, 5xx, and malformed JSON.
  4. `EvidenceTraceabilityAndSpeakerInvariantTest` — `EvidenceValidator` + PostgreSQL composite FK `fk_violations_turn_speaker`.
  5. `MalformedInputInvariantTest` — all 7 malformed dataset payloads rejected `422` + DB `chk_compliant_requires_completed`.
  6. `IdempotentReprocessingInvariantTest` — duplicate Redis deliveries + 3 manual `/reprocess` generations -> `0` duplicate violations.
  7. `FailureRecoveryDlqInvariantTest` — sanitized DLQ visibility + `ADMIN` requeue recovery.
  8. `AuditImmutabilityInvariantTest` — PostgreSQL `42501` append-only trigger rejection on `audit_logs`, `violation_reviews`, and `policy_versions`.
  9. `AdversarialAiSafetyInvariantTest` — prompt-injection, unknown policy, severity downgrade, and fabricated quote rejection.
  10. `StateTransitionInvariantTest` — `CallStateMachine` + PostgreSQL `trg_audit_calls_status_transition` trigger.
- **Held-Out BFSI Evaluation** (`datasets/eval/bfsi-heldout-eval.json`, **60 synthetic calls across 13 categories**, fixed seed `20260405`, offline `local-simulation` / `voiceguard-semantic-frame-v2`; see `datasets/README.md` for full breakdown):
  - **Call Coverage & Accuracy**: `58` decidable calls + `2/2` ambiguous/incomplete calls safely routed to `NEEDS_HUMAN_REVIEW` (`INDETERMINATE`, never `COMPLIANT`). Call Accuracy **`91.38%`** (`TP=35`, `TN=18`, `FP=0`, `FN=5`) | **False Positive Rate**: **`0.0%`** (0 FPs across 8 compliant look-alikes & 5 speaker-attribution edge cases).
  - **Multi-Label Policy Detection**: **Precision** **`100.0%`** | **Recall** **`88.64%`** | **F1** **`93.98%`** (`39/44` findings across all 7 BFSI policies).
  - **Critical-Violation Recall**: **`85.71%`** (`24/28` critical breaches caught).
  - **Honest Boundary Disclosure**: The `5` false negatives (`eval-bfsi-007`, `012`, `025`, `047`, `056`) correspond to phonetic ASR OTP (`"oh tee pee"`), spoken-word PAN/Aadhaar, an indirect euphemistic workplace threat, and a subtle indirect pricing claim — known boundaries for offline regex/semantic-frame evaluation vs. live LLM/NER. Synthetic evaluation does **not** prove real-world production accuracy.

---

## Empirical k6 Performance Benchmarks (100k Calls/Day Context)

**Environment & Configuration** (full machine-readable snapshot in [tests/load/results/server-latency-snapshot.json](tests/load/results/server-latency-snapshot.json) and methodology in [tests/load/README.md](tests/load/README.md)):
- **Host / OS**: Apple M2 (8 logical cores, 8 GiB RAM, `macOS-26.5.2-arm64`)
- **Docker**: Docker `29.6.2`, **3.826 GiB** container memory limit; all 6 images pinned by tag + `@sha256` digest
- **JVM / App**: `eclipse-temurin:21.0.6_7-jre-alpine`, `-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0`, **1 active worker** (`outbox-poll-ms=250`, `outbox-batch=100`, `worker-poll-ms=150`, `worker-batch=25`)
- **PostgreSQL / Redis**: `postgres:16.8-alpine` (HikariCP `max=20`, `min=5`, `timeout=10s`), `redis:7.4.2-alpine` (`--appendonly yes --save 60 1`, `timeout=5s`), `grafana/k6:0.55.0`
- **Scale Baseline**: `100,000 calls/day` = `1.16 calls/sec` sustained average (`~15–20 calls/sec` peak business-hours burst); **1,489 total benchmark calls processed** (`0.00%` error).

| Latency Stage | Benchmark 1 / Full Window (`1,489` calls; `20→60→80→20 RPS` × 25s + burst) | Benchmark 2 E2E Burst (`120` calls, `20` concurrent/batch) |
|---|---|---|
| **Throughput & Error Rate** | **54.84 RPS avg / 80 RPS peak** (~69× daily avg), `0.00%` error (`1,369/1,369` `202`) | **55.07 calls/sec** (`2,179 ms` drain), `0.00%` error (`120/120` `COMPLETED`) |
| **1. HTTP Ingestion Latency** | avg `16.11 ms`, p50 `7.27 ms`, **p95 `62.77 ms`**, max `287.13 ms` | avg `20.09 ms`, p50 `15.87 ms`, **p95 `49.36 ms`**, p99 `73.32 ms` |
| **2. Queue Wait Time** (`processing_started - ingested`) | avg `872.96 ms`, **p50 `998.68 ms`**, **p95 `1,406.78 ms`**, p99 `1,655.95 ms` | avg `1,069.45 ms`, **p50 `1,058.34 ms`**, **p95 `1,673.47 ms`**, p99 `1,681.90 ms` |
| **3. Audit Processing Latency** (`audit_executions.total_latency_ms`) | avg `2.46 ms`, **p50 `2.0 ms`**, **p95 `6.0 ms`**, p99 `11.0 ms` (AI p95 `1.0 ms`) | avg `1.89 ms`, **p50 `1.0 ms`**, **p95 `4.0 ms`**, p99 `7.81 ms` (AI p95 `1.0 ms`) |
| **4. End-to-End Completion** (`completed - ingested`) | avg `879.68 ms`, **p50 `1,005.53 ms`**, **p95 `1,412.34 ms`**, p99 `1,659.12 ms` | avg `1,074.78 ms`, **p50 `1,061.44 ms`**, **p95 `1,676.03 ms`**, p99 `1,689.29 ms` |

**Container Resource Footprint (`docker stats --no-stream`)**: `voiceguard-app` `536.6 MiB` (`12.93%` CPU), `voiceguard-postgres` `111.1 MiB` (`0.87%` CPU), `voiceguard-redis` `10.32 MiB` (`1.57%` CPU). Raw JSON outputs are preserved in `tests/load/results/`.

---

## Documented Limitations & Governance Boundaries

1. **Regex PII Redaction Scope**: Pre-LLM regex redaction reliably masks formatted Indian/BFSI PII (PAN, Aadhaar, mobile, email, Luhn-verified cards, account numbers, IFSC, OTP/CVV/PIN), but cannot catch spoken-out digits (*"nine eight seven..."*), ASR misspellings, or unstructured person names. `PiiRedactor` is isolated behind an interface for drop-in ML NER/DLP integration in production; all repo datasets are strictly synthetic.
2. **External LLM Latency**: Benchmark 2 runs offline with `LocalSimulationLlmAdapter`. Live external LLMs add ~500–2,500 ms network latency per call, handled asynchronously by Redis Streams consumer-group horizontal worker scaling without impacting ingestion throughput.
3. **Database Append-Only Triggers vs. Privileged DBA**: PostgreSQL `BEFORE UPDATE/DELETE` triggers (`42501`) protect `audit_logs`, `violation_reviews`, and `policy_versions` against application tampering; defending against compromised DB superusers in regulated deployments requires external WORM log shipping or cryptographic hash chaining.
