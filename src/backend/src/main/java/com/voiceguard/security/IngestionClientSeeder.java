package com.voiceguard.security;

import com.voiceguard.common.Sha256Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Component
public class IngestionClientSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(IngestionClientSeeder.class);

    private final VoiceGuardSecurityProperties properties;
    private final IngestionClientRepository repository;

    public IngestionClientSeeder(
            VoiceGuardSecurityProperties properties,
            IngestionClientRepository repository
    ) {
        this.properties = properties;
        this.repository = repository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!properties.getSeed().isEnabled()) {
            return;
        }
        var cfg = properties.getSeed().getIngestionClient();
        if (cfg == null || isBlank(cfg.getClientKeyId()) || isBlank(cfg.getTenantId())
                || isBlank(cfg.getSourceSystem()) || isBlank(cfg.getApiKey())) {
            return;
        }

        if (repository.findByClientKeyId(cfg.getClientKeyId()).isPresent()) {
            return;
        }

        String apiKeyHash = Sha256Util.sha256Hex(cfg.getApiKey());
        if (repository.findByApiKeyHashAndActiveTrue(apiKeyHash).isPresent()) {
            return;
        }

        IngestionClientEntity client = new IngestionClientEntity(
                UUID.randomUUID(),
                cfg.getClientKeyId().trim(),
                cfg.getTenantId().trim(),
                cfg.getSourceSystem().trim(),
                apiKeyHash,
                cfg.getName() != null && !cfg.getName().isBlank() ? cfg.getName().trim() : cfg.getClientKeyId().trim(),
                true,
                Instant.now()
        );
        repository.save(client);
        log.info("Seeded ingestion client [clientKeyId={}, tenant={}, sourceSystem={}]",
                client.getClientKeyId(), client.getTenantId(), client.getSourceSystem());
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
