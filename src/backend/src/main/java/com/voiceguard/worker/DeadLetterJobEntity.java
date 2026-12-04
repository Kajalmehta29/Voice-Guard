package com.voiceguard.worker;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "dead_letter_jobs")
public class DeadLetterJobEntity {

    @Id
    private UUID id;

    @Column(name = "call_id", nullable = false)
    private UUID callId;

    @Column(name = "stream_message_id", length = 100)
    private String streamMessageId;

    @Column(name = "error_category", nullable = false, length = 64)
    private String errorCategory;

    @Column(name = "failure_reason", nullable = false)
    private String failureReason;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> payloadJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    private DeadLetterStatus status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "requeued_at")
    private Instant requeuedAt;

    @Column(name = "requeued_by", length = 150)
    private String requeuedBy;

    protected DeadLetterJobEntity() {
    }

    public DeadLetterJobEntity(
            UUID id,
            UUID callId,
            String streamMessageId,
            String errorCategory,
            String failureReason,
            int attemptCount,
            Map<String, Object> payloadJson,
            Instant createdAt
    ) {
        this.id = id;
        this.callId = callId;
        this.streamMessageId = streamMessageId;
        this.errorCategory = errorCategory;
        this.failureReason = failureReason;
        this.attemptCount = attemptCount;
        this.payloadJson = payloadJson;
        this.status = DeadLetterStatus.OPEN;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCallId() {
        return callId;
    }

    public String getStreamMessageId() {
        return streamMessageId;
    }

    public String getErrorCategory() {
        return errorCategory;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public int getAttemptCount() {
        return attemptCount;
    }

    public Map<String, Object> getPayloadJson() {
        return payloadJson;
    }

    public DeadLetterStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getRequeuedAt() {
        return requeuedAt;
    }

    public String getRequeuedBy() {
        return requeuedBy;
    }

    public void markRequeued(String actorId, Instant now) {
        this.status = DeadLetterStatus.REQUEUED;
        this.requeuedBy = actorId;
        this.requeuedAt = now;
    }

    @Override
    public String toString() {
        return "DeadLetterJobEntity{id=" + id + ", callId=" + callId + ", errorCategory='" + errorCategory + "', status=" + status + "}";
    }
}
