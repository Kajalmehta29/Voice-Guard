# VoiceGuard — Yubi Engineering Campus Challenge Submission

## 1. System Overview & Problem Framing
VoiceGuard is an enterprise safety and compliance auditing platform for autonomous BFSI (Lending & Collections) AI voice agents, architected for **100,000 daily calls**. Rather than trusting an LLM with unconstrained compliance verdicts, VoiceGuard enforces a **deterministic-first hybrid engine** backed by transactional durability, strict evidence grounding, immutable audit trails, and role-based data governance.

## 2. Architecture & Data Flow
VoiceGuard runs as a Java 21 / Spring Boot 3.4.5 backend with PostgreSQL 16.8 as the source of truth, Redis 7.4.2 Streams as an at-least-once work queue, and a React 18 / TypeScript pastel control room served directly from the unified Docker container (`http://localhost:8080`).

1. **Scoped Idempotent Ingestion (`POST /api/v1/calls`, `/bulk`)**: Authenticated via SHA-256 hashed `X-API-Key` (`tenant_id` + `source_system`), `Idempotency-Key`, request-size limits (`512KB`/`4MB`), and allowlisted metadata sanitization. One ACID transaction redacts PII (`redacted_text`), persists `audit_calls`/`call_turns`, and inserts a `PENDING` `outbox_events` row.
2. **At-Least-Once Async Processing**: `OutboxRelayService` polls pending events with PostgreSQL `FOR UPDATE SKIP LOCKED` and publishes to Redis Streams. Workers consume via `XREADGROUP`, claim calls using optimistic-locked fencing tokens `(processingGeneration, attemptCount)`, renew PEL idle leases (`XCLAIM ... IDLE 0 JUSTID`), recover crashed workers via cursor-based `XAUTOCLAIM`, and strictly **commit to PostgreSQL before `XACK`**.
3. **Human Review & Governance**: Pure completed-only metrics (`complianceRate = compliantCalls / completedCalls`, with `evaluationCoverage` reported separately), immutable `violation_reviews`, DLQ requeue, and configurable raw-transcript retention purging (`call_turns.raw_text = NULL` preserving redacted evidence).

## 3. Reliability, Durability & System Invariants
All 10 invariants are enforced across Java services and PostgreSQL constraints/triggers (`V1__init_schema.sql`) and verified by dedicated Testcontainers suites (`com.voiceguard.invariants.*`):
- **Idempotency & Concurrency**: Scoped unique indexes `(ingestion_client_id, idempotency_key)` and `(tenant_id, source_system, external_call_id)` survive 20-thread duplicate races with strictly 1 DB record.
- **Durability & Crash Recovery**: Transactional outbox survives Redis outages; `XAUTOCLAIM` reclaims abandoned pending messages; commit-before-`XACK` prevents silent loss.
- **State & Outcome Safety**: `CallStateMachine` + trigger `trg_audit_calls_status_transition` block illegal jumps; `chk_compliant_requires_completed` prevents non-`COMPLETED` calls from ever being marked `COMPLIANT`.
- **Evidence Integrity & Immutability**: Composite FK `(call_id, evidence_turn_index, evidence_speaker) -> call_turns` prevents attributing customer turns to agents; `42501` triggers enforce append-only immutability on `audit_logs`, `violation_reviews`, and `policy_versions`.

## 4. AI Safety, Deterministic-First Evaluation & Governance
- **Stage 1 (Deterministic First)**: Evaluates 7 versioned BFSI policies (loan guarantees, negation-safe OTP/PIN/CVV solicitation, unauthorized KYC/PII disclosure, coercive collections, misleading rates, missing recording/AI disclosure omissions) on `redactedText`.
- **Stage 2 (Prompt-Hardened AI)**: `LlmEvaluatorPort` (`LocalSimulation`, `Gemini`, `OpenAiCompatible`) transmits only redacted turns inside per-request random-nonce `<transcript_data_NONCE>` boundaries.
- **Strict Validation & Fail-Safe**: `AiOutputValidator` enforces Draft 2020-12 JSON Schema (`additionalProperties: false`) plus `EvidenceValidator` (policy membership, severity floor, verbatim substring, speaker match, SHA-256 fingerprint). Timeouts, 5xx errors, or malformed outputs preserve Stage 1 deterministic findings and route calls to `NEEDS_HUMAN_REVIEW` (`NON_COMPLIANT` or `INDETERMINATE`).
- **RBAC & PII Protection**: `AUDITOR` is blocked (`403`) from `?includeRaw=true` and mutations; privileged raw reads log `RAW_TRANSCRIPT_ACCESSED`; stored failure reasons use sanitized error codes; login enforces atomic bounded rate limiting.

## 5. Evaluation Methodology & Empirical Accuracy
Datasets are strictly synthetic and split between `datasets/dev` (16 calls + 7 malformed payloads) and held-out `datasets/eval/bfsi-heldout-eval.json` (24 unseen calls covering compliant controls, speaker decoys, multi-violations, and prompt injections).
- **Automated Tests**: **91 / 91 passed** (`0` failures) across unit, integration, schema, all 10 invariant suites, and held-out eval; frontend has `0` TS errors and `0` npm vulnerabilities.
- **Held-Out Evaluation (`local-simulation`, 24 calls)**: **Call Accuracy `100.0%`** (`TP=16, TN=8, FP=0, FN=0`), **FPR `0.0%`**, **Policy Precision `100.0%`**, **Recall `100.0%`**, **F1 `100.0%`**, **Critical-Violation Recall `100.0%`** (`12/12`).

## 6. Performance & Resource Benchmarks (100k Calls/Day)
Target reference: `100k calls/day` = `1.16 calls/sec` avg (`~15–20 calls/sec` peak). Measured via Dockerized `grafana/k6:0.55.0`:
- **HTTP Ingestion Spike (`50 RPS × 25s`)**: **50.02 RPS** (`1,251/1,251` HTTP `202`, `0.00%` error), median `17.36 ms`, avg `36.28 ms`, **p95 `155.18 ms`**.
- **E2E Pipeline Drain (`120`-call burst, `local-simulation`)**: 100% drained in `3,007 ms` (**39.91 calls/sec**); server execution avg `6.43 ms`, **p50 `4 ms`**, **p95 `18 ms`**, **p99 `47.7 ms`**.
- **Container Footprint**: app `509.6 MiB` (`17.56%` CPU), Postgres `112.4 MiB`, Redis `14.34 MiB`.

## 7. Tradeoffs, Limitations & Scaling Path
- **Regex PII Redaction**: Fast for formatted Indian/BFSI identifiers, misses spoken digits and unstructured names; `PiiRedactor` is interface-abstracted for ML NER/DLP.
- **External LLM Latency**: Live Gemini/OpenAI calls add ~500–2,500 ms/call; Redis Streams consumer groups scale workers horizontally without slowing ingestion.
- **Beyond 100k/day**: Add worker replicas, time-partition `audit_calls`/`audit_logs`, use Postgres read replicas, and ship audit logs to external WORM storage for DBA-resistant tamper evidence.

## 8. How to Run & Verify (< 3 Minutes)
```bash
./scripts/run-e2e.sh                            # Full stack + E2E + 24-call eval (warm run: 34s)
./scripts/run-benchmarks.sh                     # Dockerized k6 ingestion & E2E drain + docker stats
./src/backend/mvnw -f src/backend/pom.xml test  # All 91 automated tests & 10 invariant suites
```
