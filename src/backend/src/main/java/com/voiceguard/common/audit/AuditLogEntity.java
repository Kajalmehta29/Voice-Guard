package com.voiceguard.common.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;

@Entity
@Table(name = "audit_logs")
public class AuditLogEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "entity_type", nullable = false, length = 64)
    private String entityType;

    @Column(name = "entity_id", nullable = false, length = 120)
    private String entityId;

    @Column(name = "action", nullable = false, length = 80)
    private String action;

    @Column(name = "actor_id", nullable = false, length = 150)
    private String actorId;

    @Column(name = "actor_role", nullable = false, length = 32)
    private String actorRole;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_state_json", columnDefinition = "jsonb")
    private Map<String, Object> beforeStateJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_state_json", columnDefinition = "jsonb")
    private Map<String, Object> afterStateJson;

    @Column(name = "correlation_id", length = 120)
    private String correlationId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AuditLogEntity() {
    }

    public AuditLogEntity(
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorRole,
            Map<String, Object> beforeStateJson,
            Map<String, Object> afterStateJson,
            String correlationId,
            Instant createdAt
    ) {
        this.entityType = entityType;
        this.entityId = entityId;
        this.action = action;
        this.actorId = actorId;
        this.actorRole = actorRole;
        this.beforeStateJson = beforeStateJson;
        this.afterStateJson = afterStateJson;
        this.correlationId = correlationId;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public String getEntityType() {
        return entityType;
    }

    public String getEntityId() {
        return entityId;
    }

    public String getAction() {
        return action;
    }

    public String getActorId() {
        return actorId;
    }

    public String getActorRole() {
        return actorRole;
    }

    public Map<String, Object> getBeforeStateJson() {
        return beforeStateJson;
    }

    public Map<String, Object> getAfterStateJson() {
        return afterStateJson;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "AuditLogEntity{id=" + id + ", entityType='" + entityType + "', entityId='" + entityId + "', action='" + action + "'}";
    }
}
