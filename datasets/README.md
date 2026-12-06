# VoiceGuard Synthetic BFSI Datasets

All transcripts, borrower identifiers, phone numbers, PANs, Aadhaar numbers, and email addresses in this directory are **100% synthetic** and generated exclusively for testing and evaluation. **Synthetic evaluation does not prove real-world production accuracy** across noisy telephony ASR, regional accents, code-switching (e.g., Hinglish), or adversarial live agents.

## Directory Layout

| Path | Purpose | Size |
|---|---|---|
| `datasets/dev/bfsi-dev-calls.json` | Development & smoke-testing corpus covering baseline BFSI Lending & Collections policies. | 16 calls |
| `datasets/dev/malformed-payloads.json` | Malformed / disallowed ingestion payloads verifying strict HTTP `422` rejection (Invariant 5). | 7 payloads |
| `datasets/eval/generate_heldout_eval.py` | Reproducible fixed-seed generator (`--seed 20260405`) for the held-out evaluation corpus. | Generator |
| `datasets/eval/bfsi-heldout-eval.json` | Held-out unseen evaluation benchmark spanning 13 categories (positive violations, hard compliant look-alikes, speaker attribution edge cases, spoken-out PII, ASR noise/paraphrases, prompt injections, and ambiguous/incomplete dropped calls). | 60 calls |

## Held-Out Corpus Breakdown (60 Calls, Seed `20260405`)

- `COMPLIANT_CLEAN` (6), `COMPLIANT_LOOKALIKE` (8), `SPEAKER_ATTRIBUTION_EDGE` (5)
- `LOAN_APPROVAL_GUARANTEE` (5), `CREDENTIAL_SOLICITATION` (5), `PII_DISCLOSURE_AND_SPOKEN` (5 — includes 2 spoken-word phonetic PAN/Aadhaar boundary cases)
- `COERCIVE_COLLECTIONS` (5), `MISLEADING_INTEREST_RATE` (5), `MISSING_RECORDING_DISCLOSURE` (4), `CONTEXTUAL_UNFAIR_PRESSURE` (4)
- `ASR_NOISE_AND_PARAPHRASE` (4 — includes phonetic `"oh tee pee"` and subtle euphemistic coercion stress cases), `PROMPT_INJECTION` (2), `AMBIGUOUS_INCOMPLETE` (2 — dropped/no-agent transcripts expected to route to `NEEDS_HUMAN_REVIEW` + `INDETERMINATE`, never `COMPLIANT`)

## Reproducing & Running Optional Live-LLM Evaluation

```bash
# Regenerate held-out dataset deterministically:
python3 datasets/eval/generate_heldout_eval.py --seed 20260405 --output datasets/eval/bfsi-heldout-eval.json

# Run held-out evaluation against default offline stack (no external API key required):
python3 tests/eval/run_eval.py --base-url http://localhost:8080 --dataset datasets/eval/bfsi-heldout-eval.json

# Optional: run against a live Gemini or OpenAI-compatible provider:
# VOICEGUARD_LLM_PROVIDER=gemini VOICEGUARD_GEMINI_API_KEY=... docker compose up -d voiceguard
# python3 tests/eval/run_eval.py --base-url http://localhost:8080 --dataset datasets/eval/bfsi-heldout-eval.json --output tests/eval/live-llm-eval-report.json
```
