package com.voiceguard.ingestion;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "agents")
public class AgentEntity {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 100)
    private String tenantId;

    @Column(name = "external_agent_id", nullable = false, length = 120)
    private String externalAgentId;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "domain", nullable = false, length = 100)
    private String domain;

    @Column(name = "model_version", length = 100)
    private String modelVersion;

    @Column(name = "active", nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AgentEntity() {
    }

    public AgentEntity(
            UUID id,
            String tenantId,
            String externalAgentId,
            String name,
            String domain,
            String modelVersion,
            boolean active,
            Instant createdAt
    ) {
        this.id = id;
        this.tenantId = tenantId;
        this.externalAgentId = externalAgentId;
        this.name = name;
        this.domain = domain;
        this.modelVersion = modelVersion;
        this.active = active;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getExternalAgentId() {
        return externalAgentId;
    }

    public String getName() {
        return name;
    }

    public String getDomain() {
        return domain;
    }

    public String getModelVersion() {
        return modelVersion;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "AgentEntity{id=" + id + ", tenantId='" + tenantId + "', externalAgentId='" + externalAgentId + "'}";
    }
}
