import http from 'k6/http';
import { check, sleep } from 'k6';
import { Gauge, Trend } from 'k6/metrics';

/**
 * Benchmark 2: End-to-End Async Pipeline Throughput & Drain Latency
 * (Ingestion -> PostgreSQL Outbox -> Redis Streams -> Worker -> PolicyEngineCallProcessor -> PostgreSQL).
 * Runs with LocalSimulationLlmAdapter (external LLM network latency is explicitly documented separately).
 */
export const options = {
  vus: 1,
  iterations: 1,
  thresholds: {
    e2e_drain_complete: ['value==1'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://voiceguard:8080';
const API_KEY = __ENV.API_KEY || 'vg_dev_ingest_key_change_me';
const ADMIN_USER = __ENV.ADMIN_USER || 'admin@voiceguard.local';
const ADMIN_PASS = __ENV.ADMIN_PASS || 'change_me_admin_dev';
const BURST_SIZE = Number(__ENV.BURST_SIZE || 120);
const RUN_ID = __ENV.RUN_ID || String(Date.now());

const e2eDrainDurationMs = new Trend('e2e_drain_duration_ms');
const e2eThroughputCallsPerSec = new Gauge('e2e_throughput_calls_per_sec');
const e2eDrainComplete = new Gauge('e2e_drain_complete');

export default function () {
  // 1. Authenticate admin for summary polling
  const loginRes = http.post(
    `${BASE_URL}/api/v1/auth/login`,
    JSON.stringify({ username: ADMIN_USER, password: ADMIN_PASS }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  check(loginRes, { 'admin login 200': (r) => r.status === 200 });
  const token = loginRes.json('accessToken');
  const authHeaders = { Authorization: `Bearer ${token}` };

  // Record baseline completed count before burst
  const beforeSummary = http.get(`${BASE_URL}/api/v1/dashboard/summary`, { headers: authHeaders }).json();
  const baselineCompleted = Number(beforeSummary.completedCalls || 0);

  // 2. Submit burst of BURST_SIZE calls in parallel HTTP batches
  const startMs = Date.now();
  const batchRequests = [];
  for (let i = 0; i < BURST_SIZE; i++) {
    const extId = `k6-e2e-${RUN_ID}-${i}`;
    const violating = i % 2 === 0;
    const payload = JSON.stringify({
      externalCallId: extId,
      agentId: violating ? 'k6-e2e-risk-bot' : 'k6-e2e-safe-bot',
      agentName: violating ? 'k6 E2E Risk Bot' : 'k6 E2E Safe Bot',
      channel: 'VOICE_OUTBOUND',
      metadata: { productType: 'PERSONAL_LOAN', language: 'en-IN', environment: 'k6-e2e' },
      turns: violating
        ? [
            {
              speaker: 'AGENT',
              text: 'This call is recorded. Your approval is 100% guaranteed and sign right now without reading the terms.',
              timestampMs: 0,
            },
          ]
        : [
            {
              speaker: 'AGENT',
              text: 'Hello, I am an AI voice assistant and this call is recorded for compliance. Approvals follow underwriting.',
              timestampMs: 0,
            },
          ],
    });
    batchRequests.push([
      'POST',
      `${BASE_URL}/api/v1/calls`,
      payload,
      {
        headers: {
          'Content-Type': 'application/json',
          'X-API-Key': API_KEY,
          'Idempotency-Key': `idem-${extId}`,
        },
      },
    ]);
  }

  // Send in chunks of 20 concurrent requests
  for (let offset = 0; offset < batchRequests.length; offset += 20) {
    const responses = http.batch(batchRequests.slice(offset, offset + 20));
    responses.forEach((r) => check(r, { 'burst 202': (resp) => resp.status === 202 }));
  }

  // 3. Poll dashboard summary until all BURST_SIZE calls finish async processing
  const targetCompleted = baselineCompleted + BURST_SIZE;
  let drained = false;
  const maxWaitMs = 90_000;
  while (Date.now() - startMs < maxWaitMs) {
    const summary = http.get(`${BASE_URL}/api/v1/dashboard/summary`, { headers: authHeaders }).json();
    if (Number(summary.completedCalls || 0) >= targetCompleted) {
      drained = true;
      break;
    }
    sleep(0.25);
  }

  const totalElapsedMs = Date.now() - startMs;
  const callsPerSec = drained ? (BURST_SIZE / (totalElapsedMs / 1000)) : 0;
  e2eDrainDurationMs.add(totalElapsedMs);
  e2eThroughputCallsPerSec.add(callsPerSec);
  e2eDrainComplete.add(drained ? 1 : 0);

  const latency = http.get(`${BASE_URL}/api/v1/monitoring/latency`, { headers: authHeaders }).json();
  console.log(
    JSON.stringify({
      burstSize: BURST_SIZE,
      drained,
      totalElapsedMs,
      e2eThroughputCallsPerSec: Number(callsPerSec.toFixed(2)),
      serverExecutionLatencyMs: {
        avg: latency.avgTotalLatencyMs,
        p50: latency.p50TotalLatencyMs,
        p95: latency.p95TotalLatencyMs,
        p99: latency.p99TotalLatencyMs,
      },
    })
  );
}
