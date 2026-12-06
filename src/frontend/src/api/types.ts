export type UserRole = 'ADMIN' | 'REVIEWER' | 'AUDITOR';

export type CallStatus =
  | 'INGESTED'
  | 'QUEUED'
  | 'PROCESSING'
  | 'RETRY_SCHEDULED'
  | 'COMPLETED'
  | 'NEEDS_HUMAN_REVIEW'
  | 'DEAD_LETTERED';

export type ComplianceOutcome =
  | 'PENDING'
  | 'COMPLIANT'
  | 'NON_COMPLIANT'
  | 'INDETERMINATE';

export type Speaker = 'AGENT' | 'CUSTOMER' | 'SYSTEM';

export type PolicySeverity = 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW';

export type TargetSpeaker = 'AGENT' | 'CUSTOMER' | 'BOTH' | 'SYSTEM';

export type EvaluationMode = 'DETERMINISTIC' | 'AI_CONTEXTUAL' | 'HYBRID';

export type DetectionSource = 'DETERMINISTIC' | 'AI_CONTEXTUAL';

export type EvidenceType = 'QUOTE_MATCH' | 'OMISSION';

export type ReviewStatus =
  | 'OPEN'
  | 'IN_REVIEW'
  | 'CONFIRMED'
  | 'DISMISSED'
  | 'ESCALATED'
  | 'RESOLVED';

export type DeadLetterStatus = 'OPEN' | 'REQUEUED' | 'RESOLVED';

export interface ProblemDetail {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  errorCode?: string;
  correlationId?: string;
  fieldErrors?: Record<string, string>;
}

export interface PageResponse<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
}

export interface AuthUser {
  username: string;
  role: UserRole;
}

export interface LoginResponse {
  accessToken: string;
  tokenType: string;
  expiresInSeconds: number;
  username: string;
  role: UserRole;
}

export interface CallSummary {
  callId: string;
  tenantId: string;
  sourceSystem: string;
  externalCallId: string;
  agentId: string;
  channel: string | null;
  status: CallStatus;
  complianceOutcome: ComplianceOutcome;
  processingGeneration: number;
  attemptCount: number;
  ingestedAt: string;
  completedAt: string | null;
}

export interface CallTurn {
  turnIndex: number;
  speaker: Speaker;
  redactedText: string;
  rawText?: string | null;
  timestampMs: number | null;
}

export interface CallExecution {
  executionId: string;
  processingGeneration: number;
  attemptNumber: number;
  workerId: string;
  evaluatorVersion: string;
  policyBundleSha256: string;
  policyBundleSnapshot: Array<Record<string, unknown>>;
  deterministicStatus: 'SUCCEEDED' | 'FAILED';
  aiStatus: 'SUCCEEDED' | 'FAILED' | 'TIMEOUT' | 'MALFORMED_OUTPUT' | 'SKIPPED';
  aiProvider: string;
  aiModelId: string;
  aiLatencyMs: number | null;
  totalLatencyMs: number;
  validationErrors: string[];
  evaluatedAt: string;
  startedAt: string;
  finishedAt: string;
}

export interface CallViolation {
  violationId: string;
  policyId: string;
  policyCode: string;
  policyName: string;
  policyVersionId: string;
  policyVersion: number;
  detectionSource: DetectionSource;
  severity: PolicySeverity;
  reviewStatus: ReviewStatus;
  evidenceType: EvidenceType;
  summary: string;
  explanation: string;
  rawModelScore: number | null;
  evidenceTurnIndex: number;
  evidenceSpeaker: Speaker;
  evidenceStartOffset: number | null;
  evidenceEndOffset: number | null;
  evidenceQuote: string;
  fingerprintHash: string;
  createdAt: string;
  updatedAt: string;
}

export interface CallDetail {
  callId: string;
  tenantId: string;
  sourceSystem: string;
  externalCallId: string;
  agentId: string;
  channel: string | null;
  status: CallStatus;
  complianceOutcome: ComplianceOutcome;
  processingGeneration: number;
  attemptCount: number;
  lastErrorCode: string | null;
  lastErrorMessage: string | null;
  metadata: Record<string, unknown> | null;
  callStartedAt: string | null;
  callEndedAt: string | null;
  ingestedAt: string;
  completedAt: string | null;
  rawPurgedAt: string | null;
  rawIncluded: boolean;
  turns: CallTurn[];
  executions: CallExecution[];
  violations: CallViolation[];
}

export interface IngestCallRequest {
  externalCallId: string;
  agentId: string;
  agentName?: string;
  agentDomain?: string;
  channel?: string;
  metadata?: Record<string, unknown>;
  turns: Array<{
    speaker: Speaker;
    text: string;
    timestampMs: number;
  }>;
}

export interface IngestCallResponse {
  callId: string;
  externalCallId: string;
  status: CallStatus;
  idempotencyStatus: string;
  ingestedAt: string;
}

export interface ViolationSummary {
  violationId: string;
  callId: string;
  externalCallId: string | null;
  agentId: string | null;
  policyId: string;
  policyCode: string;
  policyName: string;
  policyVersionId: string;
  policyVersion: number;
  detectionSource: DetectionSource;
  severity: PolicySeverity;
  reviewStatus: ReviewStatus;
  evidenceType: EvidenceType;
  summary: string;
  rawModelScore: number | null;
  evidenceTurnIndex: number;
  evidenceSpeaker: Speaker;
  evidenceQuote: string;
  createdAt: string;
  updatedAt: string;
}

export interface ReviewEntry {
  reviewId: string;
  reviewerId: string;
  reviewerRole: string;
  previousStatus: ReviewStatus;
  newStatus: ReviewStatus;
  resolutionNote: string;
  createdAt: string;
}

export interface ViolationDetail {
  violationId: string;
  callId: string;
  externalCallId: string;
  agentId: string;
  policyId: string;
  policyCode: string;
  policyName: string;
  policyCategory: string;
  policyVersionId: string;
  policyVersion: number;
  detectionSource: DetectionSource;
  severity: PolicySeverity;
  reviewStatus: ReviewStatus;
  evidenceType: EvidenceType;
  summary: string;
  explanation: string;
  rawModelScore: number | null;
  evidenceTurnIndex: number;
  evidenceSpeaker: Speaker;
  evidenceStartOffset: number | null;
  evidenceEndOffset: number | null;
  evidenceQuote: string;
  fingerprintHash: string;
  rawPurgedAt: string | null;
  rawIncluded: boolean;
  anchorTurn: CallTurn | null;
  reviews: ReviewEntry[];
  createdAt: string;
  updatedAt: string;
}

export interface PolicyItem {
  id: string;
  policyVersionId: string;
  code: string;
  active: boolean;
  version: number;
  name: string;
  category: string;
  severity: PolicySeverity;
  targetSpeaker: TargetSpeaker;
  evaluationMode: EvaluationMode;
  ruleConfig: Record<string, unknown>;
  configSha256: string;
  createdAt: string;
  updatedAt: string;
}

export interface DashboardSummary {
  totalCalls: number;
  completedCalls: number;
  pendingCalls: number;
  needsHumanReviewCalls: number;
  deadLetteredCalls: number;
  compliantCalls: number;
  nonCompliantCalls: number;
  indeterminateCalls: number;
  complianceRate: number | null;
  evaluationCoverage: number;
  totalViolations: number;
  criticalViolations: number;
  highViolations: number;
  openReviewViolations: number;
}

export interface AgentMetrics {
  agentId: string;
  externalAgentId: string;
  agentName: string;
  domain: string | null;
  modelVersion: string | null;
  totalCalls: number;
  completedCalls: number;
  compliantCalls: number;
  nonCompliantCalls: number;
  needsHumanReviewCalls: number;
  complianceRate: number | null;
  evaluationCoverage: number;
  violationCount: number;
  criticalViolationCount: number;
}

export interface PolicyMetrics {
  policyId: string;
  code: string;
  name: string;
  category: string;
  severity: PolicySeverity;
  active: boolean;
  currentVersion: number;
  violationCount: number;
  openViolationCount: number;
  confirmedViolationCount: number;
  dismissedViolationCount: number;
}

export interface TrendBucket {
  date: string;
  totalCalls: number;
  completedCalls: number;
  compliantCalls: number;
  nonCompliantCalls: number;
  needsHumanReviewCalls: number;
  violationCount: number;
  complianceRate: number | null;
}

export interface ActivityFeed {
  recentCalls: Array<{
    callId: string;
    externalCallId: string;
    agentName: string;
    status: CallStatus;
    complianceOutcome: ComplianceOutcome;
    violationCount: number;
    ingestedAt: string;
    completedAt: string | null;
  }>;
  recentViolations: Array<{
    violationId: string;
    callId: string;
    externalCallId: string;
    policyCode: string;
    severity: PolicySeverity;
    reviewStatus: ReviewStatus;
    detectionSource: DetectionSource;
    summary: string;
    createdAt: string;
  }>;
}

export interface QueueMetrics {
  redisReachable: boolean;
  streamKey: string;
  consumerGroup: string;
  streamLength: number;
  consumerGroupPending: number;
  redisDlqStreamLength: number;
  outboxPending: number;
  outboxPublished: number;
  outboxFailed: number;
  dlqOpenJobs: number;
  dlqRequeuedJobs: number;
  callsByStatus: Record<string, number>;
  capturedAt: string;
}

export interface WorkerHeartbeat {
  workerId: string;
  hostname: string;
  status: 'ACTIVE' | 'DRAINING' | 'STOPPED';
  activeJobs: number;
  processedCount: number;
  failedCount: number;
  lastHeartbeatAt: string;
  stale: boolean;
}

export interface LatencyMetrics {
  executionCount: number;
  avgTotalLatencyMs: number | null;
  p50TotalLatencyMs: number | null;
  p95TotalLatencyMs: number | null;
  p99TotalLatencyMs: number | null;
  avgAiLatencyMs: number | null;
  p95AiLatencyMs: number | null;
  aiStatusBreakdown: Record<string, number>;
  capturedAt: string;
}

export interface DeadLetterJob {
  id: string;
  callId: string;
  streamMessageId: string | null;
  errorCategory: string;
  failureReason: string;
  attemptCount: number;
  status: DeadLetterStatus;
  createdAt: string;
  requeuedAt: string | null;
  requeuedBy: string | null;
}

export interface PurgeResult {
  retentionDays: number;
  cutoff: string;
  purgedCalls: number;
  purgedTurns: number;
  executedAt: string;
}

export interface AuditLogItem {
  id: number;
  entityType: string;
  entityId: string;
  action: string;
  actorId: string;
  actorRole: string;
  beforeState: Record<string, unknown> | null;
  afterState: Record<string, unknown> | null;
  correlationId: string | null;
  createdAt: string;
}
