package com.voiceguard.security;

import java.util.UUID;

public record IngestionClientPrincipal(
        UUID clientId,
        String clientKeyId,
        String tenantId,
        String sourceSystem,
        String name
) {
}
