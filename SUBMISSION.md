**Submission Header:** Problem 4 – AI Voice Agent Safety & Invariant Verification
**Candidate Name:** Kajal Mehta
**Institution & Roll Identifier:** Vellore Institute Of Technology | 23BCE10234
**GitHub Repository Link:** https://github.com/Kajalmehta29/Voice-Guard
**Target Commit Hash:** [Exact Frozen Commit SHA]

## 1. Problem Definition
Autonomous BFSI (Lending & Collections) AI voice agents at **100,000 daily calls** risk unauthorized loan guarantees, OTP/PIN/CVV solicitation, PII exposure, coercive collections threats, misleading APR claims, and missing disclosures. Pure LLM judges fail at scale and under adversarial inputs—hallucinating quotes, misattributing customer speech to agents, succumbing to prompt injections, or defaulting compliant on timeouts. VoiceGuard enforces deterministic-first policy verification, transactional durability, strict evidence grounding, and immutable governance.

## 2. Solution Approach with usecase
**User Flow:**
1. Gateways ingest calls (`POST /api/v1/calls`, `/bulk`) with `X-API-Key` and `Idempotency-Key`.
2. VoiceGuard validates payloads, redacts PII (`redacted_text`), and commits `audit_calls`, `call_turns`, and a `PENDING` `outbox_events` row atomically (`202 Accepted`).
3. Workers run 7 versioned BFSI rules deterministically first, then prompt-hardened contextual AI on redacted text, validating outputs via JSON Schema and verbatim offsets.
4. Reviewers inspect grounded highlights, access audited raw transcripts (`?includeRaw=true`), and record immutable reviews; admins version policies, requeue DLQ jobs, and purge aged raw text.

**Trade-Off Rationale:** Decoupling ingestion from AI evaluation via Outbox + Redis Streams trades ~150–400 ms async lag for zero dropped calls, burst absorption, and provider-outage resilience.

## 3. User Interface Design wherever applicable
A React 18 / TypeScript pastel glass Control Room (`http://localhost:8080`) enforces RBAC (`ADMIN`, `REVIEWER`, `AUDITOR`) across: **Dashboard** (completed-only **Compliance Pulse** arc gauge, separate **Evaluation Coverage** bar, KPI sparklines, charts, live stream), **Calls & Ingestion Modal**, **Call Detail** (inline quote highlights, jump-to-turn, RBAC-locked raw toggle, execution snapshots), **Violations Workbench**, **Policies Manager**, **Monitoring & DLQ Ops**, and **Audit Logs**.

## 4. System Architecture & Technical Approach
**Formulation:** `complianceRate = compliantCalls / completedCalls` (`null` if `0`), never distorted by pending/review/DLQ calls; `evaluationCoverage = completedCalls / totalCalls` is separate. Finding idempotency uses `SHA-256(callId|policyCode|source|turnIndex|speaker|normalizedQuote)`. Worker fencing `(processingGeneration, attemptCount)` blocks stale overwrites.

**Primitives:** Java 21 / Spring Boot 3.4.5, PostgreSQL 16.8 (`FOR UPDATE SKIP LOCKED`, composite FKs, `PERCENTILE_CONT`, PL/pgSQL triggers), Redis 7.4.2 Streams (`XREADGROUP`, cursor `XAUTOCLAIM`, `XCLAIM IDLE 0 JUSTID` lease renewal, commit-before-`XACK`), NetworkNT JSON Schema Draft 2020-12, and `LlmEvaluatorPort` (`LocalSimulation` compositional semantic-frame evaluator + live `Gemini` and `OpenAiCompatible` adapters).

## 5. Invariants, Concurrency & Edge Conditions
Ten invariants are enforced across Java and PostgreSQL (`V1__init_schema.sql`) and verified via Testcontainers (`com.voiceguard.invariants.*`): scoped idempotency surviving **20-thread duplicate races** (1 row); outbox Redis-outage survival + `XAUTOCLAIM` crash reclaim; critical deterministic findings preserved across AI timeouts/5xx/malformed JSON; composite FK `(call_id, evidence_turn_index, evidence_speaker)` blocking customer-to-agent attribution; `422` rejection + `chk_compliant_requires_completed`; zero duplicates across 3 reprocesses and duplicate deliveries; sanitized DLQ recovery; `42501` append-only triggers (`audit_logs`, `violation_reviews`, `policy_versions`); nonce-bounded prompt-injection defense; and DB state-transition triggers. Edge tests cover unseen paraphrases, negated warnings (*"never share your OTP"*), custom admin AI policies, body-size limits (`413`), and atomic login throttling (`429`).

## 6. Empirical Benchmarks & Performance Metrics
**Environment & Baseline:** Apple M2 (8 cores, 8 GiB RAM), Docker Desktop (3.83 GiB limit), Java 21, Postgres 16.8, Redis 7.4.2, `grafana/k6:0.55.0`. Baseline: 100k calls/day = `1.16/s` avg (`~15–20/s` peak); synthetic BFSI dev (16 calls + 7 malformed) and held-out eval (24 unseen calls), offline `voiceguard-semantic-frame-v2`.
- **Tests:** **94/94 Maven tests passed**; frontend `0` TS errors, `0` npm vulnerabilities; `make run` runtime+E2E **`14s`**.
- **Held-Out Eval (24 calls):** Accuracy **`100.0%`**, FPR **`0.0%`**, Policy P/R/F1 **`1.0000`**, Critical recall **`100.0%`** (`12/12`, `1.51s`).
- **k6 Dynamic Ingestion (`20→60→80→20 RPS`, 25s):** **`54.84 RPS` avg / `80 RPS` peak** (`1,369/1,369` `202`, `0.00%` error), p50 **`6.74 ms`**, **p95 `21.11 ms`**.
- **k6 E2E Drain (120 calls):** **`59.64 calls/sec`** (`2,012 ms`), server exec p50 **`3 ms`**, **p95 `13 ms`**, **p99 `34.2 ms`**.
- **Resources:** app `519.5 MiB` (`6.33%` CPU), Postgres `109.2 MiB`, Redis `14.52 MiB`.

## 7. Trade-Off Analysis & Scalability Limits
- **Trade-Offs:** Regex PII redaction is deterministic/low-latency but misses spoken digits/names (`PiiRedactor` supports ML NER/DLP); offline semantic-frame evaluation ensures reproducible `< 3 min` runs while live Gemini/OpenAI adds ~500–2,500 ms/call asynchronously.
- **10× Scale (1M calls/day ≈ 11.6 avg / 150–200 peak RPS):** Bottlenecks hit single-node Postgres outbox polling, unpartitioned analytics scans, and single-JVM workers. **Remediation:** scale Redis consumer-group workers horizontally, range-partition `audit_calls`/`audit_logs`, add Postgres read replicas, and ship logs to WORM storage.

## 8. AI Assistance Audit Log (Mandatory)
**Tools Used:** Google Antigravity (Gemini) for scaffolding, Testcontainers tests, and refactoring.
**AI Bugs Diagnosed & Fixed:**
1. *Login Rate-Limit Race:* Initial `LoginRateLimiter` checked before incrementing and used an unbounded map—allowing parallel bypass/OOM. Fixed with atomic `tryAcquireAttempt` reservation + bounded lockout-preserving LRU.
2. *Credential Negation False Positive:* Initial regex flagged *"Please never share your OTP"*. Fixed via clause-scoped negation (`isNegatedInSameClause`).
3. *Crash-Recovery Lease Gap:* Initial recovery used `XPENDING`+`XCLAIM` without lease renewal. Replaced with cursor `XAUTOCLAIM` and `XCLAIM IDLE 0 JUSTID`.
