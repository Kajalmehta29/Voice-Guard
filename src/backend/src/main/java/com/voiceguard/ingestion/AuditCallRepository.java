package com.voiceguard.ingestion;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface AuditCallRepository extends JpaRepository<AuditCallEntity, UUID> {

    Optional<AuditCallEntity> findByIngestionClientIdAndIdempotencyKey(UUID ingestionClientId, String idempotencyKey);

    Optional<AuditCallEntity> findByTenantIdAndSourceSystemAndExternalCallId(
            String tenantId,
            String sourceSystem,
            String externalCallId
    );

    Page<AuditCallEntity> findAllByOrderByIngestedAtDesc(Pageable pageable);
}
