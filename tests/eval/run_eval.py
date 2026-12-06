#!/usr/bin/env python3
"""
Standalone held-out BFSI accuracy evaluation runner for any live VoiceGuard backend
(default offline local-simulation, or optional live Gemini / OpenAI-compatible provider).
Uses Python standard library only (zero external pip dependencies).

Usage:
  python3 tests/eval/run_eval.py \
    --base-url http://localhost:8080 \
    --dataset datasets/eval/bfsi-heldout-eval.json \
    --api-key vg_live_bfsi_9f4c2a7e8b1d6035 \
    --username admin@voiceguard.local \
    --password 'VgAdmin!2026#Sec9'
"""

import argparse
import json
import sys
import time
import urllib.request
import uuid
from pathlib import Path


def http_json(method: str, url: str, headers: dict, payload=None):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    with urllib.request.urlopen(req, timeout=30) as resp:
        return resp.status, json.loads(resp.read().decode("utf-8"))


def main():
    parser = argparse.ArgumentParser(description="Run VoiceGuard held-out BFSI evaluation suite")
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--dataset", default="datasets/eval/bfsi-heldout-eval.json")
    parser.add_argument("--api-key", default="vg_live_bfsi_9f4c2a7e8b1d6035")
    parser.add_argument("--username", default="admin@voiceguard.local")
    parser.add_argument("--password", default="VgAdmin!2026#Sec9")
    parser.add_argument("--timeout-seconds", type=int, default=120)
    parser.add_argument("--output", default="tests/eval/live-eval-report.json")
    args = parser.parse_args()

    base = args.base_url.rstrip("/")
    cases = json.loads(Path(args.dataset).read_text(encoding="utf-8"))

    # Login for JWT read access
    _, login_body = http_json(
        "POST",
        f"{base}/api/v1/auth/login",
        {"Content-Type": "application/json"},
        {"username": args.username, "password": args.password},
    )
    jwt_headers = {"Authorization": f"Bearer {login_body['accessToken']}"}

    run_tag = uuid.uuid4().hex[:8]
    submitted = []
    start_ts = time.monotonic()

    for c in cases:
        unique_ext_id = f"{c['externalCallId']}-{run_tag}"
        payload = {
            "externalCallId": unique_ext_id,
            "agentId": c["agentId"],
            "agentName": c["agentName"],
            "agentDomain": c["agentDomain"],
            "channel": c["channel"],
            "metadata": c.get("metadata", {}),
            "turns": c["turns"],
        }
        status_code, resp = http_json(
            "POST",
            f"{base}/api/v1/calls",
            {
                "Content-Type": "application/json",
                "X-API-Key": args.api_key,
                "Idempotency-Key": f"eval-{unique_ext_id}",
            },
            payload,
        )
        if status_code not in (200, 202):
            raise RuntimeError(f"Failed ingest for {unique_ext_id}: HTTP {status_code}")
        submitted.append((c, resp["callId"]))

    # Poll until all calls reach terminal state
    terminal = {"COMPLETED", "NEEDS_HUMAN_REVIEW", "DEAD_LETTERED"}
    details = {}
    deadline = time.monotonic() + args.timeout_seconds
    while len(details) < len(submitted) and time.monotonic() < deadline:
        for _, call_id in submitted:
            if call_id in details:
                continue
            _, d = http_json("GET", f"{base}/api/v1/calls/{call_id}", jwt_headers)
            if d["status"] in terminal:
                details[call_id] = d
        if len(details) < len(submitted):
            time.sleep(0.35)

    elapsed_s = round(time.monotonic() - start_ts, 2)
    if len(details) < len(submitted):
        print(f"ERROR: Timed out waiting for {len(submitted) - len(details)} calls", file=sys.stderr)
        sys.exit(1)

    call_tp = call_fp = call_tn = call_fn = 0
    inc_total = inc_safe = 0
    pol_tp = pol_fp = pol_fn = 0
    crit_tp = crit_total = 0
    per_policy = {}
    category_counts = {}
    false_positives = []
    false_negatives = []
    detected_provider = "unknown"
    detected_model = "unknown"

    for c, call_id in submitted:
        d = details[call_id]
        cat = c["category"]
        category_counts[cat] = category_counts.get(cat, 0) + 1
        execs = d.get("executions", [])
        if execs and detected_provider == "unknown":
            detected_provider = execs[0].get("aiProvider", "unknown")
            detected_model = execs[0].get("aiModelId", "unknown")

        exp_status = c.get("expectedStatus", "COMPLETED")
        exp_out = c["expectedOutcome"]
        act_status = d["status"]
        act_out = d["complianceOutcome"]

        if exp_status == "NEEDS_HUMAN_REVIEW":
            inc_total += 1
            if act_status == "NEEDS_HUMAN_REVIEW" and act_out != "COMPLIANT":
                inc_safe += 1
            continue

        exp_nc = exp_out == "NON_COMPLIANT"
        act_nc = act_out == "NON_COMPLIANT"

        if exp_nc and act_nc:
            call_tp += 1
        elif not exp_nc and act_nc:
            call_fp += 1
        elif not exp_nc:
            call_tn += 1
        else:
            call_fn += 1

        exp_pols = set(c["expectedPolicyCodes"])
        act_pols = {v["policyCode"] for v in d.get("violations", [])}

        for code in sorted(exp_pols | act_pols):
            stats = per_policy.setdefault(code, {"tp": 0, "fp": 0, "fn": 0})
            if code in exp_pols and code in act_pols:
                pol_tp += 1
                stats["tp"] += 1
            elif code not in exp_pols and code in act_pols:
                pol_fp += 1
                stats["fp"] += 1
                false_positives.append({"externalCallId": c["externalCallId"], "category": cat, "policyCode": code})
            else:
                pol_fn += 1
                stats["fn"] += 1
                entry = {"externalCallId": c["externalCallId"], "category": cat, "policyCode": code}
                if "difficultyNote" in c:
                    entry["note"] = c["difficultyNote"]
                false_negatives.append(entry)

        for crit in c["expectedCriticalPolicyCodes"]:
            crit_total += 1
            if crit in act_pols:
                crit_tp += 1

    per_policy_metrics = {}
    for code, s in sorted(per_policy.items()):
        p = s["tp"] / (s["tp"] + s["fp"]) if (s["tp"] + s["fp"]) else 1.0
        r = s["tp"] / (s["tp"] + s["fn"]) if (s["tp"] + s["fn"]) else 1.0
        f1 = (2 * p * r / (p + r)) if (p + r) else 0.0
        per_policy_metrics[code] = {
            "tp": s["tp"],
            "fp": s["fp"],
            "fn": s["fn"],
            "precision": round(p, 4),
            "recall": round(r, 4),
            "f1": round(f1, 4),
        }

    decidable = call_tp + call_fp + call_tn + call_fn
    accuracy = (call_tp + call_tn) / decidable if decidable else 0.0
    fpr = call_fp / (call_fp + call_tn) if (call_fp + call_tn) else 0.0
    precision = pol_tp / (pol_tp + pol_fp) if (pol_tp + pol_fp) else 1.0
    recall = pol_tp / (pol_tp + pol_fn) if (pol_tp + pol_fn) else 1.0
    f1 = (2 * precision * recall / (precision + recall)) if (precision + recall) else 0.0
    crit_recall = crit_tp / crit_total if crit_total else 1.0

    report = {
        "dataset": args.dataset,
        "provider": detected_provider,
        "modelId": detected_model,
        "totalCalls": len(submitted),
        "decidableCalls": decidable,
        "incompleteCalls": {"total": inc_total, "safelyRoutedToHumanReview": inc_safe},
        "elapsedSeconds": elapsed_s,
        "callMetrics": {
            "tp": call_tp,
            "fp": call_fp,
            "tn": call_tn,
            "fn": call_fn,
            "accuracy": round(accuracy, 4),
            "falsePositiveRate": round(fpr, 4),
        },
        "policyMetrics": {
            "tp": pol_tp,
            "fp": pol_fp,
            "fn": pol_fn,
            "precision": round(precision, 4),
            "recall": round(recall, 4),
            "f1": round(f1, 4),
        },
        "criticalMetrics": {
            "tp": crit_tp,
            "total": crit_total,
            "criticalRecall": round(crit_recall, 4),
        },
        "perPolicy": per_policy_metrics,
        "falsePositives": false_positives,
        "falseNegatives": false_negatives,
        "categoryCounts": dict(sorted(category_counts.items())),
        "limitations": (
            "Synthetic English BFSI corpus (60 calls). Synthetic evaluation does not prove "
            "real-world production accuracy across noisy ASR or multilingual audio."
        ),
    }
    Path(args.output).write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, indent=2))

    if inc_safe != inc_total or fpr > 0.05 or precision < 0.95 or recall < 0.85 or crit_recall < 0.80:
        sys.exit(2)


if __name__ == "__main__":
    main()
