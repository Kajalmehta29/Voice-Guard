import type {
  ActivityFeed,
  AgentMetrics,
  AuditLogItem,
  AuthUser,
  CallDetail,
  CallStatus,
  CallSummary,
  ComplianceOutcome,
  DashboardSummary,
  DeadLetterJob,
  DeadLetterStatus,
  DetectionSource,
  EvaluationMode,
  IngestCallRequest,
  IngestCallResponse,
  LatencyMetrics,
  LoginResponse,
  PageResponse,
  PolicyItem,
  PolicyMetrics,
  PolicySeverity,
  ProblemDetail,
  PurgeResult,
  QueueMetrics,
  ReviewStatus,
  TargetSpeaker,
  TrendBucket,
  ViolationDetail,
  ViolationSummary,
  WorkerHeartbeat,
} from './types';

export class ApiError extends Error {
  status: number;
  errorCode: string;
  correlationId?: string;
  fieldErrors?: Record<string, string>;

  constructor(status: number, problem: ProblemDetail, fallbackMessage: string) {
    super(problem.detail || problem.title || fallbackMessage);
    this.name = 'ApiError';
    this.status = status;
    this.errorCode = problem.errorCode || `HTTP_${status}`;
    this.correlationId = problem.correlationId;
    this.fieldErrors = problem.fieldErrors;
  }
}

const TOKEN_STORAGE_KEY = 'vg_access_token';
let unauthorizedListener: (() => void) | null = null;

export function setUnauthorizedListener(cb: (() => void) | null) {
  unauthorizedListener = cb;
}

export function getStoredToken(): string | null {
  try {
    return sessionStorage.getItem(TOKEN_STORAGE_KEY);
  } catch {
    return null;
  }
}

export function setStoredToken(token: string | null) {
  try {
    if (token) {
      sessionStorage.setItem(TOKEN_STORAGE_KEY, token);
    } else {
      sessionStorage.removeItem(TOKEN_STORAGE_KEY);
    }
  } catch {
    // Ignore storage access errors in restricted frames
  }
}

function qs(params: Record<string, string | number | boolean | undefined | null>): string {
  const sp = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && v !== '') {
      sp.set(k, String(v));
    }
  }
  const str = sp.toString();
  return str ? `?${str}` : '';
}

async function request<T>(path: string, init: RequestInit = {}, skipAuth = false): Promise<T> {
  const headers = new Headers(init.headers);
  if (!headers.has('Content-Type') && init.body) {
    headers.set('Content-Type', 'application/json');
  }
  if (!skipAuth) {
    const token = getStoredToken();
    if (token && !headers.has('Authorization')) {
      headers.set('Authorization', `Bearer ${token}`);
    }
  }

  const res = await fetch(path, { ...init, headers });
  if (!res.ok) {
    let problem: ProblemDetail = {};
    try {
      problem = (await res.json()) as ProblemDetail;
    } catch {
      // Non-JSON error body
    }
    if (res.status === 401 && !skipAuth && unauthorizedListener) {
      unauthorizedListener();
    }
    throw new ApiError(res.status, problem, `Request failed with status ${res.status}`);
  }
  if (res.status === 204) {
    return undefined as T;
  }
  return (await res.json()) as T;
}

export const api = {
  // Auth
  login: (username: string, password: string) =>
    request<LoginResponse>(
      '/api/v1/auth/login',
      { method: 'POST', body: JSON.stringify({ username, password }) },
      true
    ),
  me: () => request<AuthUser>('/api/v1/auth/me'),

  // Dashboard Analytics
  getDashboardSummary: () => request<DashboardSummary>('/api/v1/dashboard/summary'),
  getAgentMetrics: () => request<AgentMetrics[]>('/api/v1/dashboard/agents'),
  getPolicyMetrics: () => request<PolicyMetrics[]>('/api/v1/dashboard/policies'),
  getTrends: (days = 14) => request<TrendBucket[]>(`/api/v1/dashboard/trends${qs({ days })}`),
  getActivity: (limit = 15) => request<ActivityFeed>(`/api/v1/dashboard/activity${qs({ limit })}`),

  // Calls & Ingestion
  listCalls: (params: {
    status?: CallStatus;
    outcome?: ComplianceOutcome;
    agentId?: string;
    search?: string;
    page?: number;
    size?: number;
  }) => request<PageResponse<CallSummary>>(`/api/v1/calls${qs(params)}`),

  getCallDetail: (callId: string, includeRaw = false) =>
    request<CallDetail>(`/api/v1/calls/${callId}${qs({ includeRaw })}`),

  reprocessCall: (callId: string) =>
    request<{ callId: string; processingGeneration: number; status: CallStatus }>(
      `/api/v1/calls/${callId}/reprocess`,
      { method: 'POST' }
    ),

  ingestCall: (apiKey: string, idempotencyKey: string, payload: IngestCallRequest) =>
    request<IngestCallResponse>(
      '/api/v1/calls',
      {
        method: 'POST',
        headers: {
          'X-API-Key': apiKey,
          'Idempotency-Key': idempotencyKey,
        },
        body: JSON.stringify(payload),
      },
      true
    ),

  // Violations & Human Review
  listViolations: (params: {
    severity?: PolicySeverity;
    reviewStatus?: ReviewStatus;
    policyId?: string;
    detectionSource?: DetectionSource;
    callId?: string;
    page?: number;
    size?: number;
  }) => request<PageResponse<ViolationSummary>>(`/api/v1/violations${qs(params)}`),

  getViolationDetail: (violationId: string, includeRaw = false) =>
    request<ViolationDetail>(`/api/v1/violations/${violationId}${qs({ includeRaw })}`),

  submitReview: (violationId: string, newStatus: ReviewStatus, resolutionNote: string) =>
    request<ViolationDetail>(`/api/v1/violations/${violationId}/reviews`, {
      method: 'POST',
      body: JSON.stringify({ newStatus, resolutionNote }),
    }),

  // Policies
  listPolicies: (activeOnly = false) =>
    request<PolicyItem[]>(`/api/v1/policies${qs({ activeOnly })}`),

  createPolicy: (payload: {
    code: string;
    name: string;
    category: string;
    severity: PolicySeverity;
    targetSpeaker: TargetSpeaker;
    evaluationMode: EvaluationMode;
    ruleConfig: Record<string, unknown>;
  }) =>
    request<PolicyItem>('/api/v1/policies', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  updatePolicy: (
    policyId: string,
    payload: {
      name: string;
      category: string;
      severity: PolicySeverity;
      targetSpeaker: TargetSpeaker;
      evaluationMode: EvaluationMode;
      ruleConfig: Record<string, unknown>;
    }
  ) =>
    request<PolicyItem>(`/api/v1/policies/${policyId}`, {
      method: 'PUT',
      body: JSON.stringify(payload),
    }),

  updatePolicyStatus: (policyId: string, active: boolean) =>
    request<PolicyItem>(`/api/v1/policies/${policyId}/status`, {
      method: 'PATCH',
      body: JSON.stringify({ active }),
    }),

  // Monitoring & Ops
  getQueueMetrics: () => request<QueueMetrics>('/api/v1/monitoring/queue'),
  getWorkers: () => request<WorkerHeartbeat[]>('/api/v1/monitoring/workers'),
  getLatencyMetrics: () => request<LatencyMetrics>('/api/v1/monitoring/latency'),
  listDlqJobs: (params: { status?: DeadLetterStatus; page?: number; size?: number }) =>
    request<PageResponse<DeadLetterJob>>(`/api/v1/monitoring/dlq${qs(params)}`),
  requeueDlqJob: (jobId: string) =>
    request<DeadLetterJob>(`/api/v1/monitoring/dlq/${jobId}/requeue`, { method: 'POST' }),
  purgeRawTranscripts: (olderThanDays?: number) =>
    request<PurgeResult>(`/api/v1/monitoring/retention/purge${qs({ olderThanDays })}`, {
      method: 'POST',
    }),

  // Audit Logs
  listAuditLogs: (params: {
    entityType?: string;
    entityId?: string;
    action?: string;
    actorRole?: string;
    page?: number;
    size?: number;
  }) => request<PageResponse<AuditLogItem>>(`/api/v1/audit-logs${qs(params)}`),
};
