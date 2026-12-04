package com.voiceguard.security;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "ingestion_clients")
public class IngestionClientEntity {

    @Id
    private UUID id;

    @Column(name = "client_key_id", nullable = false, unique = true, length = 100)
    private String clientKeyId;

    @Column(name = "tenant_id", nullable = false, length = 100)
    private String tenantId;

    @Column(name = "source_system", nullable = false, length = 100)
    private String sourceSystem;

    @Column(name = "api_key_hash", nullable = false, unique = true, length = 128)
    private String apiKeyHash;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "active", nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected IngestionClientEntity() {
    }

    public IngestionClientEntity(
            UUID id,
            String clientKeyId,
            String tenantId,
            String sourceSystem,
            String apiKeyHash,
            String name,
            boolean active,
            Instant createdAt
    ) {
        this.id = id;
        this.clientKeyId = clientKeyId;
        this.tenantId = tenantId;
        this.sourceSystem = sourceSystem;
        this.apiKeyHash = apiKeyHash;
        this.name = name;
        this.active = active;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getClientKeyId() {
        return clientKeyId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getSourceSystem() {
        return sourceSystem;
    }

    public String getApiKeyHash() {
        return apiKeyHash;
    }

    public String getName() {
        return name;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    @Override
    public String toString() {
        return "IngestionClientEntity{id=" + id + ", clientKeyId='" + clientKeyId + "', tenantId='" + tenantId + "', sourceSystem='" + sourceSystem + "'}";
    }
}
