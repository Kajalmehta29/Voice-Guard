#!/usr/bin/env python3
"""
Standalone held-out BFSI accuracy evaluation runner for a live VoiceGuard backend.
Uses Python standard library only (zero external pip dependencies).

Usage:
  python3 tests/eval/run_eval.py \
    --base-url http://localhost:8080 \
    --dataset datasets/eval/bfsi-heldout-eval.json \
    --api-key vg_dev_ingest_key_change_me \
    --username admin@voiceguard.local \
    --password change_me_admin_dev
"""

import argparse
import json
import sys
import time
import urllib.error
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
    parser.add_argument("--api-key", default="vg_dev_ingest_key_change_me")
    parser.add_argument("--username", default="admin@voiceguard.local")
    parser.add_argument("--password", default="change_me_admin_dev")
    parser.add_argument("--timeout-seconds", type=int, default=90)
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
            time.sleep(0.5)

    elapsed_s = round(time.monotonic() - start_ts, 2)
    if len(details) < len(submitted):
        print(f"ERROR: Timed out waiting for {len(submitted) - len(details)} calls", file=sys.stderr)
        sys.exit(1)

    call_tp = call_fp = call_tn = call_fn = 0
    pol_tp = pol_fp = pol_fn = 0
    crit_tp = crit_total = 0
    mismatches = []

    for c, call_id in submitted:
        d = details[call_id]
        exp_out = c["expectedOutcome"]
        act_out = d["complianceOutcome"]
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

        for code in exp_pols | act_pols:
            if code in exp_pols and code in act_pols:
                pol_tp += 1
            elif code not in exp_pols and code in act_pols:
                pol_fp += 1
            else:
                pol_fn += 1

        for crit in c["expectedCriticalPolicyCodes"]:
            crit_total += 1
            if crit in act_pols:
                crit_tp += 1

        if exp_out != act_out or exp_pols != act_pols:
            mismatches.append({
                "externalCallId": c["externalCallId"],
                "expectedOutcome": exp_out,
                "actualOutcome": act_out,
                "expectedPolicies": sorted(exp_pols),
                "actualPolicies": sorted(act_pols),
            })

    accuracy = (call_tp + call_tn) / len(submitted)
    fpr = call_fp / (call_fp + call_tn) if (call_fp + call_tn) else 0.0
    precision = pol_tp / (pol_tp + pol_fp) if (pol_tp + pol_fp) else 1.0
    recall = pol_tp / (pol_tp + pol_fn) if (pol_tp + pol_fn) else 1.0
    f1 = (2 * precision * recall / (precision + recall)) if (precision + recall) else 0.0
    crit_recall = crit_tp / crit_total if crit_total else 1.0

    report = {
        "dataset": args.dataset,
        "totalCalls": len(submitted),
        "elapsedSeconds": elapsed_s,
        "callAccuracy": round(accuracy, 4),
        "falsePositiveRate": round(fpr, 4),
        "policyPrecision": round(precision, 4),
        "policyRecall": round(recall, 4),
        "policyF1": round(f1, 4),
        "criticalRecall": round(crit_recall, 4),
        "mismatches": mismatches,
    }
    Path(args.output).write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, indent=2))

    if crit_recall < 1.0 or precision < 0.95 or recall < 0.95 or fpr > 0.05:
        sys.exit(2)


if __name__ == "__main__":
    main()
