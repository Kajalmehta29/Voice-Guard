package com.voiceguard.ingestion;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AgentRepository extends JpaRepository<AgentEntity, UUID> {

    Optional<AgentEntity> findByTenantIdAndExternalAgentId(String tenantId, String externalAgentId);

    @Modifying
    @Query(value = """
            INSERT INTO agents (id, tenant_id, external_agent_id, name, domain, model_version, active, created_at)
            VALUES (:id, :tenantId, :externalAgentId, :name, :domain, :modelVersion, TRUE, :createdAt)
            ON CONFLICT (tenant_id, external_agent_id) DO NOTHING
            """, nativeQuery = true)
    void insertIfAbsent(
            @Param("id") UUID id,
            @Param("tenantId") String tenantId,
            @Param("externalAgentId") String externalAgentId,
            @Param("name") String name,
            @Param("domain") String domain,
            @Param("modelVersion") String modelVersion,
            @Param("createdAt") Instant createdAt
    );
}
