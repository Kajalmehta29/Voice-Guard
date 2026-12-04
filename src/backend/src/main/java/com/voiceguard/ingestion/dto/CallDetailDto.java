package com.voiceguard.ingestion.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.ingestion.Speaker;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record CallDetailDto(
        UUID callId,
        String tenantId,
        String sourceSystem,
        String externalCallId,
        UUID agentId,
        String channel,
        CallStatus status,
        ComplianceOutcome complianceOutcome,
        int processingGeneration,
        int attemptCount,
        Map<String, Object> metadata,
        Instant callStartedAt,
        Instant callEndedAt,
        Instant ingestedAt,
        Instant completedAt,
        Instant rawPurgedAt,
        boolean rawIncluded,
        List<TurnDto> turns
) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TurnDto(
            int turnIndex,
            Speaker speaker,
            String redactedText,
            String rawText,
            Long timestampMs
    ) {
    }
}
