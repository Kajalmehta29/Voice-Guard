**Problem Number & Title:** Problem 4 – AI Voice Agent Safety & Invariant Verification
**Candidate Name:** Kajal Mehta
**Institution & Roll Identifier:** Vellore Institute Of Technology | 23BCE10234
**GitHub URL:** https://github.com/Kajalmehta29/Voice-Guard
**Target Commit Hash:** bd321fb201e82bd8d13e1f04e466382983483148

## 1. Problem Definition
Autonomous BFSI Lending and Collections voice agents at **100,000 daily calls** risk loan guarantees, credential solicitation (OTP, PIN, CVV), PII leaks, coercive threats, misleading APR claims, and omitted disclosures. Pure LLM judges fail at scale—hallucinating quotes, misattributing customer speech to agents, obeying prompt injections, or defaulting compliant on timeouts. VoiceGuard enforces deterministic-first verification, transactional durability, verbatim grounding, and immutable governance.

## 2. Solution Approach
1. Gateways ingest calls (`POST /api/v1/calls`, `/bulk`) with `X-API-Key` and `Idempotency-Key`.
2. VoiceGuard validates payloads, redacts PII (`redacted_text`), and commits `audit_calls`, `call_turns`, and a `PENDING` `outbox_events` row atomically (`202`).
3. Workers run 7 versioned BFSI rules deterministically first, then prompt-hardened contextual AI on redacted text, validating JSON Schema outputs and verbatim offsets.
4. Reviewers inspect grounded highlights, view audited raw transcripts (`?includeRaw=true`), and record immutable reviews; admins version policies, requeue DLQ jobs, and purge aged raw text.

Outbox and Redis Streams decoupling trades ~1s queue lag for zero dropped calls, burst absorption, and provider-outage resilience.

## 3. User Interface Design
A React 18 TypeScript pastel Control Room (`http://localhost:8080`) enforces RBAC (`ADMIN`, `REVIEWER`, `AUDITOR`) across: **Dashboard** (completed-only **Compliance Pulse** gauge, separate **Evaluation Coverage** bar, sparklines, charts, live stream), **Calls**, **Call Detail** (inline highlights, jump-to-turn, RBAC raw toggle, execution snapshots), **Violations**, **Policies**, **Monitoring & DLQ**, and **Audit Logs**.

## 4. System Architecture & Technical Approach
**Formulation:** `complianceRate = compliantCalls / completedCalls` (`null` if `0`), unaffected by pending, review, or DLQ calls; `evaluationCoverage = completedCalls / totalCalls` is separate. Finding idempotency uses `SHA-256(callId|policyCode|source|turnIndex|speaker|normalizedQuote)`. Worker fencing `(processingGeneration, attemptCount)` prevents stale overwrites.

**Primitives:** Java 21, Spring Boot 3.4.5, PostgreSQL 16.8 (`SKIP LOCKED`, composite FKs, `PERCENTILE_CONT`, triggers), Redis 7.4.2 Streams (`XREADGROUP`, cursor `XAUTOCLAIM`, `XCLAIM IDLE 0 JUSTID` lease renewal, commit-before-`XACK`), NetworkNT JSON Schema Draft 2020-12, and `LlmEvaluatorPort` (`LocalSimulation`, `Gemini`, `OpenAiCompatible`). Docker images are `@sha256` digest-pinned.

## 5. Invariants, Concurrency & Edge Conditions
Ten invariants are enforced across Java and PostgreSQL (`V1__init_schema.sql`) via Testcontainers: scoped idempotency surviving **20-thread races** (1 row); Redis-outage outbox recovery and `XAUTOCLAIM` reclaim; critical findings preserved across AI timeouts, 5xx, and malformed JSON; composite FK `(call_id, evidence_turn_index, evidence_speaker)` blocking customer-to-agent attribution; `422` rejection and `chk_compliant_requires_completed`; zero duplicates across 3 reprocesses and redeliveries; sanitized DLQ requeue; `42501` append-only triggers (`audit_logs`, `violation_reviews`, `policy_versions`); nonce-bounded prompt-injection defense; and state-transition triggers. Edge tests cover paraphrases, negated warnings, custom AI policies, `413` caps, and `429` login throttling.

## 6. Empirical Benchmarks & Performance Metrics
**Environment:** Apple M2 (8 cores, 8 GiB RAM, macOS), Docker Desktop (3.83 GiB), JVM `MaxRAMPercentage=75.0`, 1 worker (outbox 250ms/100, worker 150ms/25), HikariCP 20/5, Redis 7.4.2 AOF, `k6:0.55.0`. Baseline: 100k daily calls (`1.16/s` avg, `15-20/s` peak).
- **Tests & E2E:** **94/94 Maven tests passed**; `0` TS errors; `0` npm vulnerabilities. Warm `make run` E2E finished in **`85s`** (`62s` build, `17s` health, `6s` E2E/eval; **PASS** `< 180s`). Uncached `--no-cache` took `285s` pre-optimization (`262s` sequential build); parallelizing `Dockerfile` cut build to ~`121s` (full uncached re-run deferred).
- **Held-Out Eval (60 synthetic calls, 13 categories, offline `voiceguard-semantic-frame-v2`):** 58 decidable plus 2 incomplete routed to `NEEDS_HUMAN_REVIEW`. Accuracy **`91.38%`**, FPR **`0.0%`**, Precision **`100.0%`**, Recall **`88.64%`**, F1 **`93.98%`**, Critical Recall **`85.71%`** (`24/28`). Five FNs reflect offline limits (phonetic OTP, spoken PAN/Aadhaar, euphemistic threat, indirect pricing); synthetic data does not prove production accuracy.
- **k6 Benchmarks (1,489 calls, `0.00%` error):** Ingestion ramp (20–80 RPS, 25s, 1,369 calls): **`54.84 RPS` avg** (`80` peak), p50 **`7.27ms`**, p95 **`62.77ms`**. E2E burst (120 calls, 20 concurrent): **`55.07 calls/s`** (`2,179ms`); separated p95 latencies—HTTP **`49.36ms`**, queue wait **`1,673ms`** (p50 `1,058ms`), audit processing **`4.0ms`** (p50 `1.0ms`), E2E completion **`1,676ms`** (p50 `1,061ms`). RAM: app `536.6MiB`, Postgres `111.1MiB`, Redis `10.32MiB`. Raw JSON benchmark summaries are preserved in results.

## 7. Trade-Off Analysis & Scalability Limits
Regex redaction misses spoken digits and person names (`PiiRedactor` supports ML NER/DLP); offline simulation ensures deterministic runs while live LLMs add ~500–2,500ms asynchronously. At **10× scale (1M daily calls, 150–200 peak RPS)**, Postgres outbox polling, unpartitioned tables, and one worker bottleneck; remediate via horizontal Redis consumer-group workers, partitioned `audit_calls`/`audit_logs`, read replicas, and WORM log shipping.

## 8. AI Assistance Audit Log
**Tools:** Google Antigravity (Gemini) for scaffolding, Testcontainers tests, and refactoring.
**AI Bugs Diagnosed & Fixed:**
1. *Login Rate-Limit Race:* Check-then-increment map allowed bypass/OOM; fixed via atomic `tryAcquireAttempt` and bounded lockout-preserving LRU.
2. *Credential Negation FP:* Regex flagged *"never share your OTP"*; fixed via clause-scoped negation (`isNegatedInSameClause`).
3. *Lease Gap:* Recovery lacked lease renewal; replaced with cursor `XAUTOCLAIM` and `XCLAIM IDLE 0 JUSTID`.
