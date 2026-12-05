package com.voiceguard.ingestion;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AuditCallRepository extends JpaRepository<AuditCallEntity, UUID>, JpaSpecificationExecutor<AuditCallEntity> {

    Optional<AuditCallEntity> findByIngestionClientIdAndIdempotencyKey(UUID ingestionClientId, String idempotencyKey);

    Optional<AuditCallEntity> findByTenantIdAndSourceSystemAndExternalCallId(
            String tenantId,
            String sourceSystem,
            String externalCallId
    );

    Page<AuditCallEntity> findAllByOrderByIngestedAtDesc(Pageable pageable);

    long countByStatus(CallStatus status);

    long countByStatusIn(Collection<CallStatus> statuses);

    long countByStatusAndComplianceOutcome(CallStatus status, ComplianceOutcome outcome);

    long countByComplianceOutcome(ComplianceOutcome outcome);

    List<AuditCallEntity> findTop20ByOrderByIngestedAtDesc();

    @Query("""
            SELECT c FROM AuditCallEntity c
            WHERE c.rawPurgedAt IS NULL
              AND COALESCE(c.completedAt, c.ingestedAt) <= :cutoff
            ORDER BY c.ingestedAt ASC
            """)
    List<AuditCallEntity> findEligibleForRawPurge(@Param("cutoff") Instant cutoff, Pageable pageable);
}
