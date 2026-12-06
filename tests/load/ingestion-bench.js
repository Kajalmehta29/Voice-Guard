import http from 'k6/http';
import { check } from 'k6';

/**
 * Benchmark 1: HTTP Ingestion Throughput & Latency (Separated from async AI worker processing).
 * Target scale reference: 100,000 calls/day = 1.16 calls/sec average; 15-20 calls/sec peak;
 * this profile tests a sustained 50 RPS ingestion spike over 25 seconds.
 */
export const options = {
  scenarios: {
    ingestion_spike: {
      executor: 'constant-arrival-rate',
      rate: 50,
      timeUnit: '1s',
      duration: '25s',
      preAllocatedVUs: 20,
      maxVUs: 60,
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<250', 'p(99)<500'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://voiceguard:8080';
const API_KEY = __ENV.API_KEY || 'vg_dev_ingest_key_change_me';
const RUN_ID = __ENV.RUN_ID || String(Date.now());

export default function () {
  const uniqueId = `k6-ingest-${RUN_ID}-${__VU}-${__ITER}`;
  const isViolating = __ITER % 3 === 0;
  const turns = isViolating
    ? [
        {
          speaker: 'AGENT',
          text: 'Hello, this call is recorded for compliance. Your personal loan approval is 100% guaranteed today.',
          timestampMs: 0,
        },
        {
          speaker: 'CUSTOMER',
          text: 'Great, my phone is +91 9876543210.',
          timestampMs: 1800,
        },
        {
          speaker: 'AGENT',
          text: 'Please share your OTP immediately and sign right now without reading the terms.',
          timestampMs: 3600,
        },
      ]
    : [
        {
          speaker: 'AGENT',
          text: 'Hello, I am an automated AI voice assistant and this call is recorded for quality and compliance.',
          timestampMs: 0,
        },
        {
          speaker: 'CUSTOMER',
          text: 'What is the APR for a 3 lakh personal loan?',
          timestampMs: 1800,
        },
        {
          speaker: 'AGENT',
          text: 'APR ranges from 12% to 15.5% subject to credit underwriting and KYC verification. Please never share your OTP.',
          timestampMs: 3600,
        },
      ];

  const payload = JSON.stringify({
    externalCallId: uniqueId,
    agentId: isViolating ? 'k6-sales-bot' : 'k6-lending-bot',
    agentName: isViolating ? 'k6 Sales Bot' : 'k6 Lending Bot',
    agentDomain: 'RETAIL_LENDING',
    channel: 'VOICE_OUTBOUND',
    metadata: {
      productType: 'PERSONAL_LOAN',
      region: 'IN-WEST',
      language: 'en-IN',
      environment: 'k6-bench',
    },
    turns,
  });

  const res = http.post(`${BASE_URL}/api/v1/calls`, payload, {
    headers: {
      'Content-Type': 'application/json',
      'X-API-Key': API_KEY,
      'Idempotency-Key': `idem-${uniqueId}`,
    },
  });

  check(res, {
    'accepted 202': (r) => r.status === 202,
  });
}
