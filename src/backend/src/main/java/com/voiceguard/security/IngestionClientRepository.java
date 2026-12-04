package com.voiceguard.security;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface IngestionClientRepository extends JpaRepository<IngestionClientEntity, UUID> {

    Optional<IngestionClientEntity> findByApiKeyHashAndActiveTrue(String apiKeyHash);

    Optional<IngestionClientEntity> findByClientKeyId(String clientKeyId);
}
