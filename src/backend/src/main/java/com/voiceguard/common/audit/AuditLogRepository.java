package com.voiceguard.common.audit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

import java.util.List;

/**
 * Append-only Spring Data repository for audit_logs.
 * Intentionally does NOT extend CrudRepository to prevent update/delete operations at the app layer.
 */
public interface AuditLogRepository extends Repository<AuditLogEntity, Long> {

    AuditLogEntity save(AuditLogEntity entity);

    List<AuditLogEntity> findByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, String entityId);

    Page<AuditLogEntity> findAllByOrderByCreatedAtDesc(Pageable pageable);
}
