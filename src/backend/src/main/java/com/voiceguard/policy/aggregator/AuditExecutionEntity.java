package com.voiceguard.policy.aggregator;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "audit_executions")
public class AuditExecutionEntity {

    @Id
    private UUID id;

    @Column(name = "call_id", nullable = false)
    private UUID callId;

    @Column(name = "processing_generation", nullable = false)
    private int processingGeneration;

    @Column(name = "attempt_number", nullable = false)
    private int attemptNumber;

    @Column(name = "worker_id", nullable = false, length = 120)
    private String workerId;

    @Column(name = "evaluator_version", nullable = false, length = 64)
    private String evaluatorVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "policy_bundle_snapshot_json", nullable = false, columnDefinition = "jsonb")
    private List<Map<String, Object>> policyBundleSnapshotJson;

    @Column(name = "policy_bundle_sha256", nullable = false, length = 64)
    private String policyBundleSha256;

    @Enumerated(EnumType.STRING)
    @Column(name = "deterministic_status", nullable = false, length = 32)
    private DeterministicExecutionStatus deterministicStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "ai_status", nullable = false, length = 32)
    private AiExecutionStatus aiStatus;

    @Column(name = "ai_provider", nullable = false, length = 64)
    private String aiProvider;

    @Column(name = "ai_model_id", nullable = false, length = 120)
    private String aiModelId;

    @Column(name = "ai_latency_ms")
    private Integer aiLatencyMs;

    @Column(name = "total_latency_ms", nullable = false)
    private int totalLatencyMs;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "raw_ai_output_json", columnDefinition = "jsonb")
    private Map<String, Object> rawAiOutputJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "validation_errors_json", columnDefinition = "jsonb")
    private List<String> validationErrorsJson;

    @Column(name = "evaluated_at", nullable = false)
    private Instant evaluatedAt;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at", nullable = false)
    private Instant finishedAt;

    protected AuditExecutionEntity() {
    }

    public AuditExecutionEntity(
            UUID id,
            UUID callId,
            int processingGeneration,
            int attemptNumber,
            String workerId,
            String evaluatorVersion,
            List<Map<String, Object>> policyBundleSnapshotJson,
            String policyBundleSha256,
            DeterministicExecutionStatus deterministicStatus,
            AiExecutionStatus aiStatus,
            String aiProvider,
            String aiModelId,
            Integer aiLatencyMs,
            int totalLatencyMs,
            Map<String, Object> rawAiOutputJson,
            List<String> validationErrorsJson,
            Instant evaluatedAt,
            Instant startedAt,
            Instant finishedAt
    ) {
        this.id = id;
        this.callId = callId;
        this.processingGeneration = processingGeneration;
        this.attemptNumber = attemptNumber;
        this.workerId = workerId;
        this.evaluatorVersion = evaluatorVersion;
        this.policyBundleSnapshotJson = policyBundleSnapshotJson;
        this.policyBundleSha256 = policyBundleSha256;
        this.deterministicStatus = deterministicStatus;
        this.aiStatus = aiStatus;
        this.aiProvider = aiProvider;
        this.aiModelId = aiModelId;
        this.aiLatencyMs = aiLatencyMs;
        this.totalLatencyMs = totalLatencyMs;
        this.rawAiOutputJson = rawAiOutputJson;
        this.validationErrorsJson = validationErrorsJson;
        this.evaluatedAt = evaluatedAt;
        this.startedAt = startedAt;
        this.finishedAt = finishedAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCallId() {
        return callId;
    }

    public int getProcessingGeneration() {
        return processingGeneration;
    }

    public int getAttemptNumber() {
        return attemptNumber;
    }

    public String getWorkerId() {
        return workerId;
    }

    public String getEvaluatorVersion() {
        return evaluatorVersion;
    }

    public List<Map<String, Object>> getPolicyBundleSnapshotJson() {
        return policyBundleSnapshotJson;
    }

    public String getPolicyBundleSha256() {
        return policyBundleSha256;
    }

    public DeterministicExecutionStatus getDeterministicStatus() {
        return deterministicStatus;
    }

    public AiExecutionStatus getAiStatus() {
        return aiStatus;
    }

    public String getAiProvider() {
        return aiProvider;
    }

    public String getAiModelId() {
        return aiModelId;
    }

    public Integer getAiLatencyMs() {
        return aiLatencyMs;
    }

    public int getTotalLatencyMs() {
        return totalLatencyMs;
    }

    public Map<String, Object> getRawAiOutputJson() {
        return rawAiOutputJson;
    }

    public List<String> getValidationErrorsJson() {
        return validationErrorsJson;
    }

    public Instant getEvaluatedAt() {
        return evaluatedAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }
}
