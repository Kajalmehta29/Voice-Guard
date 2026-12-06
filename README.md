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
./scripts/run-e2e.sh
```

- **Unified Pastel Control Room UI**: `http://localhost:8080`
- **Health Endpoint**: `http://localhost:8080/actuator/health`
- **Warm E2E runtime (verified)**: **34 seconds** (budget: `< 180s`).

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
# Full backend suite (91 tests: unit, integration, Flyway schema, all 10 invariants, 24-call held-out eval)
./src/backend/mvnw -f src/backend/pom.xml test

# Frontend checks
npm --prefix src/frontend run typecheck
npm --prefix src/frontend run build
npm --prefix src/frontend audit

# Dockerized k6 benchmarks (separated HTTP ingestion spike vs. E2E pipeline drain + docker stats)
./scripts/run-benchmarks.sh

# Standalone held-out eval against any live VoiceGuard instance (supports local-simulation, gemini, openai-compatible)
python3 tests/eval/run_eval.py --base-url http://localhost:8080 --dataset datasets/eval/bfsi-heldout-eval.json
```

---

## Verified Test, Invariant & Accuracy Summary

- **Automated Backend Tests**: **91 / 91 passed** (`0` failures, `0` errors, `0` skipped) using real PostgreSQL `16.8-alpine` and Redis `7.4.2-alpine` Testcontainers.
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
- **Held-Out BFSI Evaluation** (`datasets/eval/bfsi-heldout-eval.json`, 24 unseen synthetic calls, `local-simulation` / `voiceguard-local-sim-v1`):
  - **Call Accuracy**: `100.0%` (`TP=16`, `TN=8`, `FP=0`, `FN=0`) | **False Positive Rate**: `0.0%`
  - **Multi-Label Policy Detection**: **Precision** `100.0%` | **Recall** `100.0%` | **F1** `100.0%` (`20/20` findings across all 7 BFSI rules)
  - **Critical-Violation Recall**: `100.0%` (`12/12` critical breaches caught)

---

## Empirical k6 Performance Benchmarks (100k Calls/Day Context)

Target scale reference: `100,000 calls/day` = `1.16 calls/sec` sustained average (`~15–20 calls/sec` peak business-hours burst).

| Benchmark Suite (`grafana/k6:0.55.0`) | Workload | Measured Throughput | Latency | Error Rate |
|---|---|---|---|---|
| **1. HTTP Ingestion Spike** (`tests/load/ingestion-bench.js`) | 50 RPS × 25s (`1,251` calls) | **50.02 RPS** (~43× daily avg) | median `17.36 ms`, avg `36.28 ms`, **p95 `155.18 ms`**, max `400.87 ms` | **0.00%** (`1,251/1,251` HTTP `202`) |
| **2. E2E Pipeline Drain** (`tests/load/e2e-pipeline-bench.js`, `local-simulation`) | 120-call concurrent burst drained to `COMPLETED` | **39.91 calls/sec** (~34× daily avg; `3,007 ms` total drain) | Server exec: avg `6.43 ms`, **p50 `4 ms`**, **p95 `18 ms`**, **p99 `47.7 ms`** | **0.00%** (`120/120` completed) |

**Container Resource Footprint (`docker stats --no-stream`)**: `voiceguard-app` `509.6 MiB` (`17.56%` CPU), `voiceguard-postgres` `112.4 MiB` (`0.98%` CPU), `voiceguard-redis` `14.34 MiB` (`1.13%` CPU).

---

## Documented Limitations & Governance Boundaries

1. **Regex PII Redaction Scope**: Pre-LLM regex redaction reliably masks formatted Indian/BFSI PII (PAN, Aadhaar, mobile, email, Luhn-verified cards, account numbers, IFSC, OTP/CVV/PIN), but cannot catch spoken-out digits (*"nine eight seven..."*), ASR misspellings, or unstructured person names. `PiiRedactor` is isolated behind an interface for drop-in ML NER/DLP integration in production; all repo datasets are strictly synthetic.
2. **External LLM Latency**: Benchmark 2 runs offline with `LocalSimulationLlmAdapter`. Live external LLMs add ~500–2,500 ms network latency per call, handled asynchronously by Redis Streams consumer-group horizontal worker scaling without impacting ingestion throughput.
3. **Database Append-Only Triggers vs. Privileged DBA**: PostgreSQL `BEFORE UPDATE/DELETE` triggers (`42501`) protect `audit_logs`, `violation_reviews`, and `policy_versions` against application tampering; defending against compromised DB superusers in regulated deployments requires external WORM log shipping or cryptographic hash chaining.
