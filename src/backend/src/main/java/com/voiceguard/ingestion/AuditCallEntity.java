package com.voiceguard.ingestion;

import com.voiceguard.worker.CallStateMachine;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "audit_calls")
public class AuditCallEntity {

    @Id
    private UUID id;

    @Column(name = "ingestion_client_id", nullable = false)
    private UUID ingestionClientId;

    @Column(name = "tenant_id", nullable = false, length = 100)
    private String tenantId;

    @Column(name = "source_system", nullable = false, length = 100)
    private String sourceSystem;

    @Column(name = "idempotency_key", nullable = false, length = 200)
    private String idempotencyKey;

    @Column(name = "external_call_id", nullable = false, length = 200)
    private String externalCallId;

    @Column(name = "agent_id", nullable = false)
    private UUID agentId;

    @Column(name = "channel", nullable = false, length = 50)
    private String channel;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private CallStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "compliance_outcome", nullable = false, length = 32)
    private ComplianceOutcome complianceOutcome;

    @Column(name = "payload_sha256", nullable = false, length = 64)
    private String payloadSha256;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> metadataJson;

    @Column(name = "processing_generation", nullable = false)
    private int processingGeneration;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "last_error_code", length = 100)
    private String lastErrorCode;

    @Column(name = "last_error_message")
    private String lastErrorMessage;

    @Column(name = "call_started_at")
    private Instant callStartedAt;

    @Column(name = "call_ended_at")
    private Instant callEndedAt;

    @Column(name = "ingested_at", nullable = false, updatable = false)
    private Instant ingestedAt;

    @Column(name = "processing_started_at")
    private Instant processingStartedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "raw_purged_at")
    private Instant rawPurgedAt;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    protected AuditCallEntity() {
    }

    public AuditCallEntity(
            UUID id,
            UUID ingestionClientId,
            String tenantId,
            String sourceSystem,
            String idempotencyKey,
            String externalCallId,
            UUID agentId,
            String channel,
            CallStatus status,
            ComplianceOutcome complianceOutcome,
            String payloadSha256,
            Map<String, Object> metadataJson,
            Instant callStartedAt,
            Instant callEndedAt,
            Instant ingestedAt
    ) {
        this.id = id;
        this.ingestionClientId = ingestionClientId;
        this.tenantId = tenantId;
        this.sourceSystem = sourceSystem;
        this.idempotencyKey = idempotencyKey;
        this.externalCallId = externalCallId;
        this.agentId = agentId;
        this.channel = channel;
        this.status = status;
        this.complianceOutcome = complianceOutcome;
        this.payloadSha256 = payloadSha256;
        this.metadataJson = metadataJson;
        this.processingGeneration = 1;
        this.attemptCount = 0;
        this.callStartedAt = callStartedAt;
        this.callEndedAt = callEndedAt;
        this.ingestedAt = ingestedAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getIngestionClientId() {
        return ingestionClientId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getSourceSystem() {
        return sourceSystem;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getExternalCallId() {
        return externalCallId;
    }

    public UUID getAgentId() {
        return agentId;
    }

    public String getChannel() {
        return channel;
    }

    public CallStatus getStatus() {
        return status;
    }

    public ComplianceOutcome getComplianceOutcome() {
        return complianceOutcome;
    }

    public String getPayloadSha256() {
        return payloadSha256;
    }

    public Map<String, Object> getMetadataJson() {
        return metadataJson;
    }

    public int getProcessingGeneration() {
        return processingGeneration;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public String getLastErrorCode() {
        return lastErrorCode;
    }

    public String getLastErrorMessage() {
        return lastErrorMessage;
    }

    public Instant getCallStartedAt() {
        return callStartedAt;
    }

    public Instant getCallEndedAt() {
        return callEndedAt;
    }

    public Instant getIngestedAt() {
        return ingestedAt;
    }

    public Instant getProcessingStartedAt() {
        return processingStartedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public Instant getRawPurgedAt() {
        return rawPurgedAt;
    }

    public long getVersion() {
        return version;
    }

    public void markQueued() {
        CallStateMachine.assertTransition(this.status, CallStatus.QUEUED);
        this.status = CallStatus.QUEUED;
        if (this.complianceOutcome == ComplianceOutcome.COMPLIANT) {
            this.complianceOutcome = ComplianceOutcome.PENDING;
        }
    }

    public void markProcessing(Instant startedAt) {
        CallStateMachine.assertTransition(this.status, CallStatus.PROCESSING);
        this.status = CallStatus.PROCESSING;
        this.attemptCount += 1;
        this.processingStartedAt = startedAt;
    }

    public void markCompleted(ComplianceOutcome outcome, Instant completedAt) {
        if (outcome != ComplianceOutcome.COMPLIANT && outcome != ComplianceOutcome.NON_COMPLIANT) {
            throw new IllegalArgumentException("COMPLETED status requires COMPLIANT or NON_COMPLIANT outcome, got: " + outcome);
        }
        CallStateMachine.assertTransition(this.status, CallStatus.COMPLETED);
        this.status = CallStatus.COMPLETED;
        this.complianceOutcome = outcome;
        this.completedAt = completedAt;
        this.lastErrorCode = null;
        this.lastErrorMessage = null;
    }

    public void markNeedsHumanReview(ComplianceOutcome outcome, String errorCode, String errorMessage, Instant completedAt) {
        if (outcome == ComplianceOutcome.COMPLIANT) {
            throw new IllegalArgumentException("NEEDS_HUMAN_REVIEW status cannot be marked COMPLIANT");
        }
        CallStateMachine.assertTransition(this.status, CallStatus.NEEDS_HUMAN_REVIEW);
        this.status = CallStatus.NEEDS_HUMAN_REVIEW;
        this.complianceOutcome = outcome;
        this.completedAt = completedAt;
        this.lastErrorCode = errorCode;
        this.lastErrorMessage = errorMessage;
    }

    public void markRetryScheduled(String errorCode, String errorMessage) {
        CallStateMachine.assertTransition(this.status, CallStatus.RETRY_SCHEDULED);
        this.status = CallStatus.RETRY_SCHEDULED;
        if (this.complianceOutcome == ComplianceOutcome.COMPLIANT) {
            this.complianceOutcome = ComplianceOutcome.PENDING;
        }
        this.lastErrorCode = errorCode;
        this.lastErrorMessage = errorMessage;
    }

    public void markDeadLettered(String errorCode, String errorMessage) {
        CallStateMachine.assertTransition(this.status, CallStatus.DEAD_LETTERED);
        this.status = CallStatus.DEAD_LETTERED;
        if (this.complianceOutcome == ComplianceOutcome.COMPLIANT) {
            this.complianceOutcome = ComplianceOutcome.INDETERMINATE;
        }
        this.lastErrorCode = errorCode;
        this.lastErrorMessage = errorMessage;
    }

    /**
     * Requeues a call for manual DLQ recovery or manual reprocessing.
     * Increments processingGeneration so stale Redis messages from older generations are ignored.
     */
    public void requeueForNextGeneration() {
        CallStateMachine.assertTransition(this.status, CallStatus.QUEUED);
        this.status = CallStatus.QUEUED;
        this.complianceOutcome = ComplianceOutcome.PENDING;
        this.processingGeneration += 1;
        this.attemptCount = 0;
        this.completedAt = null;
        this.processingStartedAt = null;
        this.lastErrorCode = null;
        this.lastErrorMessage = null;
    }

    public void markRawPurged(Instant purgedAt) {
        this.rawPurgedAt = purgedAt;
    }

    @Override
    public String toString() {
        return "AuditCallEntity{id=" + id + ", tenantId='" + tenantId + "', externalCallId='" + externalCallId
                + "', status=" + status + ", outcome=" + complianceOutcome + "}";
    }
}
