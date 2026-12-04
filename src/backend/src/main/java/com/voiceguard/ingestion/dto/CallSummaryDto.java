package com.voiceguard.ingestion.dto;

import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;

import java.time.Instant;
import java.util.UUID;

public record CallSummaryDto(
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
        Instant ingestedAt,
        Instant completedAt
) {
}
