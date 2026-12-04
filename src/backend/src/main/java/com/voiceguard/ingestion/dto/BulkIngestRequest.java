package com.voiceguard.ingestion.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Bulk ingestion container. Individual items are validated programmatically in the service
 * so malformed entries fail cleanly without rejecting valid calls in the same batch.
 */
public record BulkIngestRequest(
        @NotEmpty(message = "items must contain at least one call")
        @Size(max = 500, message = "bulk ingestion accepts at most 500 calls per request")
        List<BulkIngestItem> items
) {
    public record BulkIngestItem(
            String idempotencyKey,
            IngestCallRequest call
    ) {
        @Override
        public String toString() {
            return "BulkIngestItem{idempotencyKey='" + idempotencyKey + "'}";
        }
    }
}
