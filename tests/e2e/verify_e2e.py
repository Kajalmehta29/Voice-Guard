#!/usr/bin/env python3
"""
End-to-end verification script for a live Dockerized VoiceGuard deployment.
Uses Python standard library only.
"""

import argparse
import json
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path


def req(method: str, url: str, headers: dict | None = None, payload=None):
    hdrs = dict(headers or {})
    data = None
    if payload is not None:
        hdrs.setdefault("Content-Type", "application/json")
        data = json.dumps(payload).encode("utf-8")
    r = urllib.request.Request(url, data=data, method=method, headers=hdrs)
    try:
        with urllib.request.urlopen(r, timeout=20) as resp:
            body = resp.read().decode("utf-8")
            return resp.status, body
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8")


def req_json(method: str, url: str, headers: dict | None = None, payload=None):
    code, body = req(method, url, headers, payload)
    return code, (json.loads(body) if body else {})


def login(base: str, username: str, password: str) -> str:
    code, data = req_json("POST", f"{base}/api/v1/auth/login", payload={"username": username, "password": password})
    assert code == 200, f"Login failed for {username}: HTTP {code} {data}"
    return data["accessToken"]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--api-key", default="vg_dev_ingest_key_change_me")
    args = parser.parse_args()
    base = args.base_url.rstrip("/")

    # 1. Verify unified SPA frontend & health endpoint
    code, html = req("GET", f"{base}/")
    assert code == 200 and "<div id=\"root\">" in html, f"SPA root check failed: HTTP {code}"
    code, health = req_json("GET", f"{base}/actuator/health")
    assert code == 200 and health.get("status") == "UP", f"Health check failed: {code} {health}"
    print("[E2E] 1/7 Unified frontend SPA + /actuator/health UP")

    # 2. Authenticate all 3 RBAC roles
    admin_jwt = login(base, "admin@voiceguard.local", "change_me_admin_dev")
    reviewer_jwt = login(base, "reviewer@voiceguard.local", "change_me_reviewer_dev")
    auditor_jwt = login(base, "auditor@voiceguard.local", "change_me_auditor_dev")
    admin_h = {"Authorization": f"Bearer {admin_jwt}"}
    reviewer_h = {"Authorization": f"Bearer {reviewer_jwt}"}
    auditor_h = {"Authorization": f"Bearer {auditor_jwt}"}
    print("[E2E] 2/7 JWT login verified for ADMIN, REVIEWER, AUDITOR")

    # 3. Verify malformed payload rejection (422) & scoped idempotency (202 / 200 / 409)
    code, _ = req_json(
        "POST",
        f"{base}/api/v1/calls",
        headers={"X-API-Key": args.api_key, "Idempotency-Key": f"e2e-bad-{uuid.uuid4().hex[:8]}"},
        payload={"externalCallId": "bad-001", "agentId": "agent-1", "turns": []},
    )
    assert code == 422, f"Expected 422 for empty turns, got {code}"

    run_tag = uuid.uuid4().hex[:8]
    dev_calls = json.loads(Path("datasets/dev/bfsi-dev-calls.json").read_text(encoding="utf-8"))[:6]
    ingested_ids = []
    first_idem = None
    first_payload = None
    for idx, c in enumerate(dev_calls):
        ext_id = f"e2e-{c['externalCallId']}-{run_tag}"
        idem_key = f"e2e-idem-{ext_id}"
        payload = {
            "externalCallId": ext_id,
            "agentId": c["agentId"],
            "agentName": c["agentName"],
            "agentDomain": c["agentDomain"],
            "channel": c["channel"],
            "metadata": c["metadata"],
            "turns": c["turns"],
        }
        code, resp = req_json(
            "POST",
            f"{base}/api/v1/calls",
            headers={"X-API-Key": args.api_key, "Idempotency-Key": idem_key},
            payload=payload,
        )
        assert code == 202 and resp["idempotencyStatus"] == "CREATED", f"Expected 202 CREATED, got {code} {resp}"
        ingested_ids.append(resp["callId"])
        if idx == 0:
            first_idem = idem_key
            first_payload = payload

    # Exact replay -> 200 REPLAYED
    code, replay = req_json(
        "POST",
        f"{base}/api/v1/calls",
        headers={"X-API-Key": args.api_key, "Idempotency-Key": first_idem},
        payload=first_payload,
    )
    assert code == 200 and replay["idempotencyStatus"] == "REPLAYED" and replay["callId"] == ingested_ids[0]

    # Mutated payload with same key -> 409 conflict
    mutated = dict(first_payload)
    mutated["turns"] = [{"speaker": "AGENT", "text": "Mutated payload check", "timestampMs": 0}]
    code, conflict = req_json(
        "POST",
        f"{base}/api/v1/calls",
        headers={"X-API-Key": args.api_key, "Idempotency-Key": first_idem},
        payload=mutated,
    )
    assert code == 409 and conflict.get("errorCode") == "IDEMPOTENCY_KEY_PAYLOAD_MISMATCH"
    print(f"[E2E] 3/7 Malformed 422, scoped idempotency (202/200/409), and {len(ingested_ids)} dev calls ingested")

    # 4. Wait for async Outbox -> Redis Streams -> Worker -> Policy Engine completion
    deadline = time.monotonic() + 45
    completed = {}
    while len(completed) < len(ingested_ids) and time.monotonic() < deadline:
        for cid in ingested_ids:
            if cid in completed:
                continue
            code, detail = req_json("GET", f"{base}/api/v1/calls/{cid}", headers=auditor_h)
            assert code == 200
            if detail["status"] in ("COMPLETED", "NEEDS_HUMAN_REVIEW", "DEAD_LETTERED"):
                completed[cid] = detail
        if len(completed) < len(ingested_ids):
            time.sleep(0.4)
    assert len(completed) == len(ingested_ids), "Timed out waiting for async worker completion"
    assert all(d["status"] == "COMPLETED" for d in completed.values()), "Expected all dev calls to reach COMPLETED"
    print("[E2E] 4/7 Async outbox + Redis Streams + Policy Engine completed all calls")

    # 5. Verify RBAC raw transcript restriction & immutable human review workflow
    violating_call = next((d for d in completed.values() if len(d.get("violations", [])) > 0), None)
    assert violating_call is not None, "Expected at least one violating call"
    v_id = violating_call["violations"][0]["violationId"]

    code, _ = req_json("GET", f"{base}/api/v1/calls/{violating_call['callId']}?includeRaw=true", headers=auditor_h)
    assert code == 403, f"Expected AUDITOR 403 on includeRaw=true, got {code}"
    code, raw_detail = req_json("GET", f"{base}/api/v1/calls/{violating_call['callId']}?includeRaw=true", headers=reviewer_h)
    assert code == 200 and raw_detail["rawIncluded"] is True

    code, _ = req_json(
        "POST",
        f"{base}/api/v1/violations/{v_id}/reviews",
        headers=auditor_h,
        payload={"newStatus": "CONFIRMED", "resolutionNote": "Should be forbidden"},
    )
    assert code == 403, f"Expected AUDITOR 403 on review submission, got {code}"

    code, reviewed = req_json(
        "POST",
        f"{base}/api/v1/violations/{v_id}/reviews",
        headers=reviewer_h,
        payload={"newStatus": "CONFIRMED", "resolutionNote": "Verified during E2E smoke test"},
    )
    assert code == 201 and reviewed["reviewStatus"] == "CONFIRMED" and len(reviewed["reviews"]) >= 1
    print("[E2E] 5/7 RBAC raw transcript gating and immutable human review verified")

    # 6. Verify Dashboard Analytics, Monitoring & Audit Logs APIs
    code, summary = req_json("GET", f"{base}/api/v1/dashboard/summary", headers=auditor_h)
    assert code == 200 and summary["completedCalls"] >= len(ingested_ids) and summary["complianceRate"] is not None

    code, queue = req_json("GET", f"{base}/api/v1/monitoring/queue", headers=auditor_h)
    assert code == 200 and queue["redisReachable"] is True

    code, workers = req_json("GET", f"{base}/api/v1/monitoring/workers", headers=auditor_h)
    assert code == 200 and len(workers) >= 1

    code, latency = req_json("GET", f"{base}/api/v1/monitoring/latency", headers=auditor_h)
    assert code == 200 and latency["executionCount"] >= len(ingested_ids)

    code, logs = req_json("GET", f"{base}/api/v1/audit-logs?action=VIOLATION_REVIEWED", headers=auditor_h)
    assert code == 200 and logs["totalElements"] >= 1

    code, policies = req_json("GET", f"{base}/api/v1/policies", headers=admin_h)
    assert code == 200 and len(policies) >= 7
    print(
        f"[E2E] 6/7 Dashboard (complianceRate={summary['complianceRate']}, coverage={summary['evaluationCoverage']}), "
        f"Monitoring (p95={latency['p95TotalLatencyMs']}ms, workers={len(workers)}), Policies ({len(policies)}), AuditLogs verified"
    )
    print("[E2E] 7/7 End-to-end verification PASSED")


if __name__ == "__main__":
    main()
