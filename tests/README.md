# VoiceGuard Automated Test, Invariant & Benchmark Suites

VoiceGuard enforces correctness across **unit**, **PostgreSQL/Redis Testcontainers integration**, **Flyway schema**, **all 10 dedicated system invariants**, **out-of-sample adversarial generalization**, **live Docker E2E**, **held-out accuracy evaluation**, and **Dockerized k6 stress benchmarks**.

## Quick Commands

```bash
make test    # Runs all 94 Maven unit/integration/invariant/eval tests + frontend typecheck & build
make run     # Builds & launches full Docker stack + live E2E + 24-call held-out eval (< 3 min)
make bench   # Runs Dockerized grafana/k6 dynamic ramping ingestion + E2E drain + docker stats
```

## Suite Directory Index

| Suite | Location | What It Verifies |
|---|---|---|
| **10 Dedicated System Invariant Suites** | `src/backend/src/test/java/com/voiceguard/invariants/` | Scoped idempotency + 20-thread race, Redis outage + `XAUTOCLAIM` crash reclaim, critical finding preservation, speaker/quote composite FK, malformed `422` + DB check, idempotent reprocessing, DLQ visibility & requeue, append-only `42501` triggers, adversarial AI safety, and DB state-transition triggers |
| **Unit & Out-of-Sample Generalization** | `src/backend/src/test/java/com/voiceguard/unit/` | Deterministic BFSI rules, clause-scoped negation, `OutOfSampleGeneralizationTest` (unseen paraphrases + dynamic admin rubric policies), `AiOutputValidator`, `UntrustedTranscriptPromptBuilder`, `CallMetadataSanitizer`, atomic bounded `LoginRateLimiter`, `RequestSizeLimitFilter`, `SafeFailureReasonSanitizer`, `CallStateMachine` |
| **Full Pipeline Integration & Schema** | `src/backend/src/test/java/com/voiceguard/integration/` & `schema/` | Auth/RBAC, ingestion, async worker lease renewal & commit-before-`XACK`, policy engine, Phase 5 review/analytics/retention workflows, Flyway V1 trigger/constraint checks |
| **Held-Out Accuracy Eval** | `tests/eval/run_eval.py` & `HeldOutEvalAccuracyTest.java` | Evaluates 24 unseen synthetic BFSI calls (`datasets/eval/bfsi-heldout-eval.json`) for call accuracy, FPR, policy precision/recall/F1, and critical-violation recall (`tests/eval/latest-eval-report.json`) |
| **Live Container E2E** | `tests/e2e/verify_e2e.py` | Verifies unified SPA frontend, 3-role JWT RBAC, malformed `422`, `202`/`200`/`409` idempotency, async worker completion, audited raw transcript gating, immutable reviews, dashboard, monitoring, and audit logs |
| **Dockerized k6 Benchmarks** | `tests/load/ingestion-bench.js` & `e2e-pipeline-bench.js` | Dynamic ramping HTTP ingestion stress (`20 -> 60 -> 80 -> 20 RPS`) + 120-call end-to-end pipeline drain throughput and server p50/p95/p99 latency |
