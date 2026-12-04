package com.voiceguard.ingestion;

public enum CallStatus {
    INGESTED,
    QUEUED,
    PROCESSING,
    RETRY_SCHEDULED,
    COMPLETED,
    NEEDS_HUMAN_REVIEW,
    DEAD_LETTERED
}
