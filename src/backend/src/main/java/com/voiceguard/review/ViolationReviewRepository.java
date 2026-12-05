package com.voiceguard.review;

import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.UUID;

/**
 * Append-only Spring Data repository for violation_reviews (insert & read only).
 */
public interface ViolationReviewRepository extends Repository<ViolationReviewEntity, UUID> {

    ViolationReviewEntity save(ViolationReviewEntity entity);

    List<ViolationReviewEntity> findByViolationIdOrderByCreatedAtAsc(UUID violationId);

    List<ViolationReviewEntity> findTop20ByOrderByCreatedAtDesc();
}
