import http from 'k6/http';
import { check } from 'k6';

/**
 * Benchmark 1: Dynamic Ramping HTTP Ingestion Workload (Separated from async AI worker processing).
 * Target scale reference: 100,000 calls/day = 1.16 calls/sec average; 15-20 calls/sec peak.
 * Ramps dynamically 20 -> 60 -> 80 -> 20 RPS over 25 seconds (up to ~69x daily average)
 * to test resilience under sudden burst traffic.
 */
export const options = {
  scenarios: {
    dynamic_ingestion_ramp: {
      executor: 'ramping-arrival-rate',
      startRate: 20,
      timeUnit: '1s',
      preAllocatedVUs: 25,
      maxVUs: 90,
      stages: [
        { target: 60, duration: '8s' },
        { target: 80, duration: '10s' },
        { target: 20, duration: '7s' },
      ],
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<300', 'p(99)<600'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://voiceguard:8080';
const API_KEY = __ENV.API_KEY || 'vg_live_bfsi_9f4c2a7e8b1d6035';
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
