package com.voiceguard.ingestion.dto;

import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;

import java.time.Instant;
import java.util.UUID;

public record IngestCallResponse(
        UUID callId,
        String externalCallId,
        CallStatus status,
        ComplianceOutcome complianceOutcome,
        IdempotencyStatus idempotencyStatus,
        Instant ingestedAt
) {
    public enum IdempotencyStatus {
        CREATED,
        REPLAYED,
        DUPLICATE_EXTERNAL_CALL_ID
    }
}
