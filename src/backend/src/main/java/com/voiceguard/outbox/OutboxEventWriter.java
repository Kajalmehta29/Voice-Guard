package com.voiceguard.outbox;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Writes transactional outbox events inside the caller's active PostgreSQL transaction.
 * Propagation.MANDATORY enforces that outbox rows can never be persisted detached from the domain write.
 */
@Component
public class OutboxEventWriter {

    public static final String AGGREGATE_AUDIT_CALL = "AUDIT_CALL";
    public static final String EVENT_CALL_INGESTED = "CALL_INGESTED";
    public static final String EVENT_CALL_RETRY = "CALL_RETRY_ENQUEUED";
    public static final String EVENT_CALL_REQUEUED = "CALL_REQUEUED";

    private final OutboxEventRepository repository;

    public OutboxEventWriter(OutboxEventRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEventEntity writeCallIngested(
            UUID callId,
            String tenantId,
            String sourceSystem,
            int processingGeneration
    ) {
        return writeEvent(EVENT_CALL_INGESTED, callId, tenantId, sourceSystem, processingGeneration, Instant.now());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEventEntity writeCallRetry(
            UUID callId,
            String tenantId,
            String sourceSystem,
            int processingGeneration,
            Instant nextAttemptAt
    ) {
        return writeEvent(EVENT_CALL_RETRY, callId, tenantId, sourceSystem, processingGeneration, nextAttemptAt);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEventEntity writeCallRequeued(
            UUID callId,
            String tenantId,
            String sourceSystem,
            int processingGeneration
    ) {
        return writeEvent(EVENT_CALL_REQUEUED, callId, tenantId, sourceSystem, processingGeneration, Instant.now());
    }

    private OutboxEventEntity writeEvent(
            String eventType,
            UUID callId,
            String tenantId,
            String sourceSystem,
            int processingGeneration,
            Instant nextAttemptAt
    ) {
        Instant now = Instant.now();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("callId", callId.toString());
        payload.put("tenantId", tenantId);
        payload.put("sourceSystem", sourceSystem);
        payload.put("processingGeneration", processingGeneration);
        payload.put("enqueuedAt", now.toString());

        OutboxEventEntity event = new OutboxEventEntity(
                UUID.randomUUID(),
                AGGREGATE_AUDIT_CALL,
                callId,
                eventType,
                payload,
                OutboxStatus.PENDING,
                0,
                nextAttemptAt,
                now
        );
        return repository.save(event);
    }
}
