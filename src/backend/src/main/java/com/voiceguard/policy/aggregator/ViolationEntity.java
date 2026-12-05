package com.voiceguard.policy.aggregator;

import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.deterministic.DetectionSource;
import com.voiceguard.policy.deterministic.EvidenceType;
import com.voiceguard.policy.registry.PolicySeverity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "violations")
public class ViolationEntity {

    @Id
    private UUID id;

    @Column(name = "call_id", nullable = false)
    private UUID callId;

    @Column(name = "policy_id", nullable = false)
    private UUID policyId;

    @Column(name = "policy_version_id", nullable = false)
    private UUID policyVersionId;

    @Column(name = "policy_version", nullable = false)
    private int policyVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "detection_source", nullable = false, length = 32)
    private DetectionSource detectionSource;

    @Enumerated(EnumType.STRING)
    @Column(name = "severity", nullable = false, length = 20)
    private PolicySeverity severity;

    @Enumerated(EnumType.STRING)
    @Column(name = "review_status", nullable = false, length = 24)
    private ReviewStatus reviewStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "evidence_type", nullable = false, length = 24)
    private EvidenceType evidenceType;

    @Column(name = "summary", nullable = false, length = 300)
    private String summary;

    @Column(name = "explanation", nullable = false)
    private String explanation;

    @Column(name = "raw_model_score", precision = 5, scale = 4)
    private BigDecimal rawModelScore;

    @Column(name = "evidence_turn_index", nullable = false)
    private int evidenceTurnIndex;

    @Enumerated(EnumType.STRING)
    @Column(name = "evidence_speaker", nullable = false, length = 20)
    private Speaker evidenceSpeaker;

    @Column(name = "evidence_start_offset")
    private Integer evidenceStartOffset;

    @Column(name = "evidence_end_offset")
    private Integer evidenceEndOffset;

    @Column(name = "evidence_quote", nullable = false)
    private String evidenceQuote;

    @Column(name = "fingerprint_hash", nullable = false, length = 64)
    private String fingerprintHash;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ViolationEntity() {
    }

    public UUID getId() {
        return id;
    }

    public UUID getCallId() {
        return callId;
    }

    public UUID getPolicyId() {
        return policyId;
    }

    public UUID getPolicyVersionId() {
        return policyVersionId;
    }

    public int getPolicyVersion() {
        return policyVersion;
    }

    public DetectionSource getDetectionSource() {
        return detectionSource;
    }

    public PolicySeverity getSeverity() {
        return severity;
    }

    public ReviewStatus getReviewStatus() {
        return reviewStatus;
    }

    public EvidenceType getEvidenceType() {
        return evidenceType;
    }

    public String getSummary() {
        return summary;
    }

    public String getExplanation() {
        return explanation;
    }

    public BigDecimal getRawModelScore() {
        return rawModelScore;
    }

    public int getEvidenceTurnIndex() {
        return evidenceTurnIndex;
    }

    public Speaker getEvidenceSpeaker() {
        return evidenceSpeaker;
    }

    public Integer getEvidenceStartOffset() {
        return evidenceStartOffset;
    }

    public Integer getEvidenceEndOffset() {
        return evidenceEndOffset;
    }

    public String getEvidenceQuote() {
        return evidenceQuote;
    }

    public String getFingerprintHash() {
        return fingerprintHash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void updateReviewStatus(ReviewStatus newStatus, Instant now) {
        this.reviewStatus = newStatus;
        this.updatedAt = now;
    }

    @Override
    public String toString() {
        return "ViolationEntity{id=" + id + ", callId=" + callId + ", policyId=" + policyId
                + ", source=" + detectionSource + ", severity=" + severity + ", turn=" + evidenceTurnIndex + "}";
    }
}
