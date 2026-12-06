import http from 'k6/http';
import { check, sleep } from 'k6';
import { Gauge, Trend } from 'k6/metrics';

/**
 * Benchmark 2: End-to-End Async Pipeline Throughput & Stage-Separated Latency
 * (HTTP Ingestion -> PostgreSQL Outbox -> Redis Streams -> Worker -> PolicyEngineCallProcessor -> PostgreSQL).
 * Separates:
 *   1. HTTP ingestion latency (client-observed POST /api/v1/calls duration)
 *   2. Queue wait time (audit_calls.processing_started_at - audit_calls.ingested_at)
 *   3. Audit processing latency (audit_executions.total_latency_ms & ai_latency_ms)
 *   4. End-to-end call completion latency (audit_calls.completed_at - audit_calls.ingested_at)
 *
 * Runs with LocalSimulationLlmAdapter by default (external LLM network latency is documented separately).
 */
export const options = {
  vus: 1,
  iterations: 1,
  thresholds: {
    e2e_drain_complete: ['value==1'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://voiceguard:8080';
const API_KEY = __ENV.API_KEY || 'vg_live_bfsi_9f4c2a7e8b1d6035';
const ADMIN_USER = __ENV.ADMIN_USER || 'admin@voiceguard.local';
const ADMIN_PASS = __ENV.ADMIN_PASS || 'VgAdmin!2026#Sec9';
const BURST_SIZE = Number(__ENV.BURST_SIZE || 120);
const RUN_ID = __ENV.RUN_ID || String(Date.now());

const burstHttpIngestMs = new Trend('burst_http_ingest_ms');
const e2eDrainDurationMs = new Trend('e2e_drain_duration_ms');
const e2eThroughputCallsPerSec = new Gauge('e2e_throughput_calls_per_sec');
const e2eDrainComplete = new Gauge('e2e_drain_complete');
const serverQueueWaitP50Ms = new Gauge('server_queue_wait_p50_ms');
const serverQueueWaitP95Ms = new Gauge('server_queue_wait_p95_ms');
const serverAuditProcP50Ms = new Gauge('server_audit_processing_p50_ms');
const serverAuditProcP95Ms = new Gauge('server_audit_processing_p95_ms');
const serverEndToEndP50Ms = new Gauge('server_e2e_completion_p50_ms');
const serverEndToEndP95Ms = new Gauge('server_e2e_completion_p95_ms');

export default function () {
  // 1. Authenticate admin for summary & latency polling
  const loginRes = http.post(
    `${BASE_URL}/api/v1/auth/login`,
    JSON.stringify({ username: ADMIN_USER, password: ADMIN_PASS }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  check(loginRes, { 'admin login 200': (r) => r.status === 200 });
  const token = loginRes.json('accessToken');
  const authHeaders = { Authorization: `Bearer ${token}` };

  // Record baseline completed count & burst start timestamp before burst
  const beforeSummary = http.get(`${BASE_URL}/api/v1/dashboard/summary`, { headers: authHeaders }).json();
  const baselineCompleted = Number(beforeSummary.completedCalls || 0);
  const burstStartIso = new Date(Date.now() - 1000).toISOString();

  // 2. Submit burst of BURST_SIZE calls in parallel HTTP batches (20 concurrent requests/batch)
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

  const httpDurations = [];
  for (let offset = 0; offset < batchRequests.length; offset += 20) {
    const responses = http.batch(batchRequests.slice(offset, offset + 20));
    responses.forEach((r) => {
      check(r, { 'burst 202': (resp) => resp.status === 202 });
      if (r.timings && typeof r.timings.duration === 'number') {
        burstHttpIngestMs.add(r.timings.duration);
        httpDurations.push(r.timings.duration);
      }
    });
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
  const callsPerSec = drained ? BURST_SIZE / (totalElapsedMs / 1000) : 0;
  e2eDrainDurationMs.add(totalElapsedMs);
  e2eThroughputCallsPerSec.add(callsPerSec);
  e2eDrainComplete.add(drained ? 1 : 0);

  const latency = http
    .get(`${BASE_URL}/api/v1/monitoring/latency?since=${encodeURIComponent(burstStartIso)}`, {
      headers: authHeaders,
    })
    .json();

  if (latency.p50QueueWaitMs != null) serverQueueWaitP50Ms.add(latency.p50QueueWaitMs);
  if (latency.p95QueueWaitMs != null) serverQueueWaitP95Ms.add(latency.p95QueueWaitMs);
  if (latency.p50TotalLatencyMs != null) serverAuditProcP50Ms.add(latency.p50TotalLatencyMs);
  if (latency.p95TotalLatencyMs != null) serverAuditProcP95Ms.add(latency.p95TotalLatencyMs);
  if (latency.p50EndToEndLatencyMs != null) serverEndToEndP50Ms.add(latency.p50EndToEndLatencyMs);
  if (latency.p95EndToEndLatencyMs != null) serverEndToEndP95Ms.add(latency.p95EndToEndLatencyMs);

  httpDurations.sort((a, b) => a - b);
  const pct = (arr, p) => {
    if (!arr.length) return null;
    const idx = Math.min(arr.length - 1, Math.floor((p / 100) * arr.length));
    return Number(arr[idx].toFixed(2));
  };

  console.log(
    JSON.stringify({
      burstSize: BURST_SIZE,
      concurrencyPerBatch: 20,
      drained,
      totalDrainWallClockMs: totalElapsedMs,
      e2eThroughputCallsPerSec: Number(callsPerSec.toFixed(2)),
      measuredWindowSince: burstStartIso,
      completedCallsInWindow: latency.completedCallsCount,
      executionsInWindow: latency.executionCount,
      stageLatenciesMs: {
        httpIngestion: {
          p50: pct(httpDurations, 50),
          p95: pct(httpDurations, 95),
          p99: pct(httpDurations, 99),
        },
        queueWait: {
          avg: latency.avgQueueWaitMs,
          p50: latency.p50QueueWaitMs,
          p95: latency.p95QueueWaitMs,
          p99: latency.p99QueueWaitMs,
        },
        auditProcessing: {
          avg: latency.avgTotalLatencyMs,
          p50: latency.p50TotalLatencyMs,
          p95: latency.p95TotalLatencyMs,
          p99: latency.p99TotalLatencyMs,
          aiAvg: latency.avgAiLatencyMs,
          aiP95: latency.p95AiLatencyMs,
        },
        endToEndCompletion: {
          avg: latency.avgEndToEndLatencyMs,
          p50: latency.p50EndToEndLatencyMs,
          p95: latency.p95EndToEndLatencyMs,
          p99: latency.p99EndToEndLatencyMs,
        },
      },
    })
  );
}
