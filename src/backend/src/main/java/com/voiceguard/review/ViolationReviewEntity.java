package com.voiceguard.review;

import com.voiceguard.policy.aggregator.ReviewStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Append-only human review history record for a policy violation.
 * Protected against UPDATE/DELETE by PostgreSQL trigger (ERRCODE 42501).
 */
@Entity
@Table(name = "violation_reviews")
public class ViolationReviewEntity {

    @Id
    private UUID id;

    @Column(name = "violation_id", nullable = false, updatable = false)
    private UUID violationId;

    @Column(name = "reviewer_id", nullable = false, updatable = false, length = 150)
    private String reviewerId;

    @Column(name = "reviewer_role", nullable = false, updatable = false, length = 32)
    private String reviewerRole;

    @Enumerated(EnumType.STRING)
    @Column(name = "previous_status", nullable = false, updatable = false, length = 24)
    private ReviewStatus previousStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "new_status", nullable = false, updatable = false, length = 24)
    private ReviewStatus newStatus;

    @Column(name = "resolution_note", nullable = false, updatable = false)
    private String resolutionNote;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ViolationReviewEntity() {
    }

    public ViolationReviewEntity(
            UUID id,
            UUID violationId,
            String reviewerId,
            String reviewerRole,
            ReviewStatus previousStatus,
            ReviewStatus newStatus,
            String resolutionNote,
            Instant createdAt
    ) {
        this.id = id;
        this.violationId = violationId;
        this.reviewerId = reviewerId;
        this.reviewerRole = reviewerRole;
        this.previousStatus = previousStatus;
        this.newStatus = newStatus;
        this.resolutionNote = resolutionNote;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getViolationId() {
        return violationId;
    }

    public String getReviewerId() {
        return reviewerId;
    }

    public String getReviewerRole() {
        return reviewerRole;
    }

    public ReviewStatus getPreviousStatus() {
        return previousStatus;
    }

    public ReviewStatus getNewStatus() {
        return newStatus;
    }

    public String getResolutionNote() {
        return resolutionNote;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
