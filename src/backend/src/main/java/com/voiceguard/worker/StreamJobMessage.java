package com.voiceguard.worker;

import org.springframework.data.redis.connection.stream.RecordId;

import java.util.UUID;

public record StreamJobMessage(
        RecordId recordId,
        UUID callId,
        int processingGeneration,
        String eventId,
        String eventType
) {
}
