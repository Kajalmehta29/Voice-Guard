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
# 1. Start PostgreSQL, Redis, unified VoiceGuard app (API + Worker + UI) & run full E2E + 24-call held-out eval:
make run        # (delegates to ./scripts/run-e2e.sh)
```

- **Unified Pastel Control Room UI**: `http://localhost:8080`
- **Health Endpoint**: `http://localhost:8080/actuator/health`
- **Verified runtime+E2E**: **14 seconds** (warm build + E2E total: **34 seconds**; budget: `< 180s`).

### Seeded Dev Accounts (from `.env.example`)
| Role | Username | Password | Capabilities |
|---|---|---|---|
| `ADMIN` | `admin@voiceguard.local` | `change_me_admin_dev` | Full access: Policy CRUD/versioning, DLQ requeue, raw-transcript retention purge, human reviews, audited `?includeRaw=true` |
| `REVIEWER` | `reviewer@voiceguard.local` | `change_me_reviewer_dev` | Audited `?includeRaw=true`, immutable human violation reviews, call reprocessing, DLQ view |
| `AUDITOR` | `auditor@voiceguard.local` | `change_me_auditor_dev` | Read-only access to redacted transcripts, dashboard analytics, monitoring, audit logs (`403` on `?includeRaw=true` & mutations) |
| `INGESTION_CLIENT` | `X-API-Key` header | `vg_dev_ingest_key_change_me` | `POST /api/v1/calls` and `POST /api/v1/calls/bulk` only |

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
# Full backend suite (94 tests: unit, out-of-sample generalization, integration, Flyway schema, all 10 invariants, 24-call held-out eval) + frontend checks
make test

# Dockerized k6 benchmarks (dynamic ramping HTTP ingestion 20->60->80->20 RPS + E2E pipeline drain + docker stats)
make bench

# Standalone held-out eval against any live VoiceGuard instance (supports local-simulation, gemini, openai-compatible)
python3 tests/eval/run_eval.py --base-url http://localhost:8080 --dataset datasets/eval/bfsi-heldout-eval.json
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
- **Held-Out BFSI Evaluation** (`datasets/eval/bfsi-heldout-eval.json`, 24 unseen synthetic calls, `local-simulation` / `voiceguard-semantic-frame-v2`):
  - **Call Accuracy**: `100.0%` (`TP=16`, `TN=8`, `FP=0`, `FN=0`) | **False Positive Rate**: `0.0%`
  - **Multi-Label Policy Detection**: **Precision** `100.0%` | **Recall** `100.0%` | **F1** `100.0%` (`20/20` findings across all 7 BFSI rules)
  - **Critical-Violation Recall**: `100.0%` (`12/12` critical breaches caught)

---

## Empirical k6 Performance Benchmarks (100k Calls/Day Context)

**Environment**: Apple M2 (8 cores, 8 GiB RAM), Docker Desktop (3.83 GiB container limit), Java 21, PostgreSQL 16.8, Redis 7.4.2, `grafana/k6:0.55.0`. Target scale reference: `100,000 calls/day` = `1.16 calls/sec` sustained average (`~15–20 calls/sec` peak business-hours burst).

| Benchmark Suite (`grafana/k6:0.55.0`) | Workload | Measured Throughput | Latency | Error Rate |
|---|---|---|---|---|
| **1. Dynamic Ramping HTTP Ingestion** (`tests/load/ingestion-bench.js`) | Dynamic ramp `20 -> 60 -> 80 -> 20 RPS` × 25s (`1,369` calls) | **54.84 RPS avg / 80 RPS peak** (~69× daily avg) | median `6.74 ms`, avg `10.07 ms`, **p95 `21.11 ms`**, max `283.97 ms` | **0.00%** (`1,369/1,369` HTTP `202`) |
| **2. E2E Pipeline Drain** (`tests/load/e2e-pipeline-bench.js`, `voiceguard-semantic-frame-v2`) | 120-call concurrent burst drained to `COMPLETED` | **59.64 calls/sec** (~51× daily avg; `2,012 ms` total drain) | Server exec: avg `4.51 ms`, **p50 `3 ms`**, **p95 `13 ms`**, **p99 `34.2 ms`** | **0.00%** (`120/120` completed) |

**Container Resource Footprint (`docker stats --no-stream`)**: `voiceguard-app` `519.5 MiB` (`6.33%` CPU), `voiceguard-postgres` `109.2 MiB` (`0.22%` CPU), `voiceguard-redis` `14.52 MiB` (`0.64%` CPU).

---

## Documented Limitations & Governance Boundaries

1. **Regex PII Redaction Scope**: Pre-LLM regex redaction reliably masks formatted Indian/BFSI PII (PAN, Aadhaar, mobile, email, Luhn-verified cards, account numbers, IFSC, OTP/CVV/PIN), but cannot catch spoken-out digits (*"nine eight seven..."*), ASR misspellings, or unstructured person names. `PiiRedactor` is isolated behind an interface for drop-in ML NER/DLP integration in production; all repo datasets are strictly synthetic.
2. **External LLM Latency**: Benchmark 2 runs offline with `LocalSimulationLlmAdapter`. Live external LLMs add ~500–2,500 ms network latency per call, handled asynchronously by Redis Streams consumer-group horizontal worker scaling without impacting ingestion throughput.
3. **Database Append-Only Triggers vs. Privileged DBA**: PostgreSQL `BEFORE UPDATE/DELETE` triggers (`42501`) protect `audit_logs`, `violation_reviews`, and `policy_versions` against application tampering; defending against compromised DB superusers in regulated deployments requires external WORM log shipping or cryptographic hash chaining.
