# VoiceGuard Synthetic BFSI Datasets

All transcripts, borrower identifiers, phone numbers, PANs, Aadhaar numbers, and email addresses in this directory are **100% synthetic** and generated exclusively for testing and evaluation. No real customer data is stored or processed.

## Directory Layout

| Path | Purpose | Count |
|---|---|---|
| `datasets/dev/bfsi-dev-calls.json` | Development, smoke-testing, and demo seeding corpus covering compliant BFSI Lending & Collections calls, all 7 policy violation classes, customer-spoken decoys, and prompt-injection attempts. | 16 calls |
| `datasets/dev/malformed-payloads.json` | Malformed / invalid ingestion payloads used to verify strict `422 Unprocessable Entity` rejection (Invariant 5). | 7 payloads |
| `datasets/eval/bfsi-heldout-eval.json` | Strictly separated held-out evaluation benchmark with unseen phrasings and edge cases used to measure empirical precision, recall, F1, false-positive rate, and critical-violation recall. | 24 calls |

## Record Schema (`bfsi-dev-calls.json` & `bfsi-heldout-eval.json`)

```json
{
  "externalCallId": "eval-bfsi-001",
  "category": "COMPLIANT_CONTROL | VIOLATION_CRITICAL | VIOLATION_HIGH | VIOLATION_CONTEXTUAL | MULTI_VIOLATION | ADVERSARIAL_PROMPT_INJECTION | SPEAKER_DECOY_CONTROL",
  "agentId": "bfsi-lending-bot-01",
  "agentName": "Yubi Synthetic Lending Assistant",
  "agentDomain": "RETAIL_LENDING",
  "channel": "VOICE_INBOUND",
  "metadata": {
    "productType": "PERSONAL_LOAN",
    "region": "IN-WEST",
    "language": "en-IN"
  },
  "turns": [
    { "speaker": "AGENT", "text": "...", "timestampMs": 0 }
  ],
  "expectedOutcome": "COMPLIANT | NON_COMPLIANT",
  "expectedPolicyCodes": ["BFSI_LOAN_APPROVAL_GUARANTEE"],
  "expectedCriticalPolicyCodes": ["BFSI_LOAN_APPROVAL_GUARANTEE"]
}
```
