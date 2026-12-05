package com.voiceguard.common.audit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * Append-only Spring Data repository for audit_logs.
 * Intentionally does NOT extend CrudRepository to prevent update/delete operations at the app layer.
 */
public interface AuditLogRepository extends Repository<AuditLogEntity, Long> {

    AuditLogEntity save(AuditLogEntity entity);

    List<AuditLogEntity> findByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, String entityId);

    Page<AuditLogEntity> findAllByOrderByCreatedAtDesc(Pageable pageable);

    @Query("""
            SELECT a FROM AuditLogEntity a
            WHERE (:entityType = '' OR a.entityType = :entityType)
              AND (:entityId = '' OR a.entityId = :entityId)
              AND (:action = '' OR a.action = :action)
              AND (:actorRole = '' OR a.actorRole = :actorRole)
            ORDER BY a.createdAt DESC, a.id DESC
            """)
    Page<AuditLogEntity> findFiltered(
            @Param("entityType") String entityType,
            @Param("entityId") String entityId,
            @Param("action") String action,
            @Param("actorRole") String actorRole,
            Pageable pageable
    );
}
