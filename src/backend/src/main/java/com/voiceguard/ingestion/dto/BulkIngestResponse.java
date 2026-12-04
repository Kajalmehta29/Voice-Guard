package com.voiceguard.ingestion.dto;

import com.voiceguard.ingestion.CallStatus;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public record BulkIngestResponse(
        int total,
        int created,
        int replayed,
        int conflicts,
        int validationFailed,
        List<ItemResult> results
) {
    public enum ItemOutcome {
        CREATED,
        REPLAYED,
        DUPLICATE_EXTERNAL_CALL_ID,
        CONFLICT,
        VALIDATION_FAILED
    }

    public record ItemResult(
            int index,
            String idempotencyKey,
            String externalCallId,
            ItemOutcome outcome,
            UUID callId,
            CallStatus callStatus,
            String errorCode,
            String errorDetail,
            Map<String, String> fieldErrors
    ) {
    }
}
