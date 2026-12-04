package com.voiceguard.outbox;

import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.worker.RedisStreamGateway;
import com.voiceguard.worker.WorkerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Polls pending transactional outbox events with PostgreSQL FOR UPDATE SKIP LOCKED
 * and publishes them to Redis Streams with at-least-once delivery semantics.
 *
 * <p>If Redis is unavailable, events remain PENDING with bounded exponential backoff
 * so accepted calls can never silently disappear.
 */
@Service
public class OutboxRelayService {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayService.class);

    private final OutboxEventRepository outboxRepository;
    private final AuditCallRepository callRepository;
    private final RedisStreamGateway streamGateway;
    private final WorkerProperties properties;

    public OutboxRelayService(
            OutboxEventRepository outboxRepository,
            AuditCallRepository callRepository,
            RedisStreamGateway streamGateway,
            WorkerProperties properties
    ) {
        this.outboxRepository = outboxRepository;
        this.callRepository = callRepository;
        this.streamGateway = streamGateway;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${voiceguard.worker.outbox-poll-ms:500}")
    public void scheduledRelay() {
        if (!properties.isSchedulingEnabled()) {
            return;
        }
        relayPendingBatch();
    }

    @Transactional
    public int relayPendingBatch() {
        Instant now = Instant.now();
        List<OutboxEventEntity> batch = outboxRepository.lockNextPendingBatch(now, properties.getOutboxBatchSize());
        if (batch.isEmpty()) {
            return 0;
        }

        int published = 0;
        for (OutboxEventEntity event : batch) {
            UUID callId = event.getAggregateId();
            int generation = extractGeneration(event);

            try {
                streamGateway.publishAuditJob(event.getId(), callId, generation, event.getEventType());
                event.markPublished(now);
                outboxRepository.save(event);

                callRepository.findById(callId).ifPresent(call -> {
                    if (call.getStatus() == CallStatus.INGESTED || call.getStatus() == CallStatus.RETRY_SCHEDULED) {
                        call.markQueued();
                        callRepository.save(call);
                    }
                });
                published++;
            } catch (Exception ex) {
                long backoffMs = computeBackoffMs(event.getRetryCount() + 1);
                event.scheduleRetry(now.plusMillis(backoffMs));
                outboxRepository.save(event);
                log.warn("Outbox relay failed to publish to Redis [eventId={}, callId={}, retryCount={}, nextAttemptInMs={}]: {}",
                        event.getId(), callId, event.getRetryCount(), backoffMs, ex.getClass().getSimpleName());
                // Stop draining this batch if Redis is unreachable so remaining events stay immediately eligible on next tick
                break;
            }
        }
        return published;
    }

    private int extractGeneration(OutboxEventEntity event) {
        Object raw = event.getPayloadJson().get("processingGeneration");
        if (raw instanceof Number n) {
            return n.intValue();
        }
        if (raw instanceof String s) {
            try {
                return Integer.parseInt(s);
            } catch (NumberFormatException ignored) {
                return 1;
            }
        }
        return 1;
    }

    private long computeBackoffMs(int attempt) {
        long shift = Math.min(attempt - 1, 6);
        long delay = properties.getInitialBackoffMs() * (1L << shift);
        return Math.min(delay, properties.getMaxBackoffMs());
    }
}
