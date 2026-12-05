package com.voiceguard.policy.aggregator;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AuditExecutionRepository extends JpaRepository<AuditExecutionEntity, UUID> {

    List<AuditExecutionEntity> findByCallIdOrderByStartedAtDesc(UUID callId);

    boolean existsByCallIdAndProcessingGenerationAndAttemptNumber(
            UUID callId,
            int processingGeneration,
            int attemptNumber
    );
}
