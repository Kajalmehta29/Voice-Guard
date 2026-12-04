package com.voiceguard.worker;

import com.voiceguard.common.audit.AuditLogService;
import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.outbox.OutboxEventWriter;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Encapsulates isolated REQUIRES_NEW PostgreSQL transactions for worker claim,
 * fenced success commit, exponential backoff retry scheduling, and sanitized DLQ persistence.
 *
 * <p>Uses (processingGeneration, attemptCount) as a fencing token on commits so a stalled
 * worker waking up after crash recovery cannot overwrite a newer worker's execution.
 */
@Component
public class CallProcessingTransactionHelper {

    private static final String WORKER_ACTOR_ROLE = "SYSTEM_WORKER";

    private final AuditCallRepository callRepository;
    private final DeadLetterJobRepository dlqRepository;
    private final OutboxEventWriter outboxEventWriter;
    private final AuditLogService auditLogService;
    private final SafeFailureReasonSanitizer failureSanitizer;
    private final WorkerProperties properties;

    public CallProcessingTransactionHelper(
            AuditCallRepository callRepository,
            DeadLetterJobRepository dlqRepository,
            OutboxEventWriter outboxEventWriter,
            AuditLogService auditLogService,
            SafeFailureReasonSanitizer failureSanitizer,
            WorkerProperties properties
    ) {
        this.callRepository = callRepository;
        this.dlqRepository = dlqRepository;
        this.outboxEventWriter = outboxEventWriter;
        this.auditLogService = auditLogService;
        this.failureSanitizer = failureSanitizer;
        this.properties = properties;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ClaimOutcome claimForProcessing(
            UUID callId,
            int expectedGeneration,
            String streamMessageId,
            String workerId,
            boolean crashRecoveryMode
    ) {
        Optional<AuditCallEntity> opt = callRepository.findById(callId);
        if (opt.isEmpty()) {
            return ClaimOutcome.skip("CALL_NOT_FOUND");
        }

        AuditCallEntity call = opt.get();
        if (call.getProcessingGeneration() != expectedGeneration) {
            return ClaimOutcome.skip("STALE_GENERATION");
        }

        CallStatus current = call.getStatus();
        if (current == CallStatus.COMPLETED
                || current == CallStatus.NEEDS_HUMAN_REVIEW
                || current == CallStatus.DEAD_LETTERED) {
            return ClaimOutcome.skip("ALREADY_TERMINAL");
        }

        if (current == CallStatus.RETRY_SCHEDULED) {
            return ClaimOutcome.skip("RETRY_SCHEDULED_WAITING_BACKOFF");
        }

        Instant now = Instant.now();

        if (current == CallStatus.PROCESSING) {
            if (!crashRecoveryMode) {
                return ClaimOutcome.skip("ALREADY_PROCESSING");
            }
            if (call.getAttemptCount() >= properties.getMaxAttempts()) {
                DeadLetterJobEntity dlq = persistDeadLetter(
                        call, streamMessageId, workerId,
                        "WORKER_CRASH_RETRY_EXHAUSTED",
                        "WORKER_CRASH_EXHAUSTED",
                        now
                );
                return ClaimOutcome.deadLettered(dlq);
            }
            // Legal DB-enforced recovery path: PROCESSING -> RETRY_SCHEDULED -> QUEUED -> PROCESSING
            call.markRetryScheduled(
                    "WORKER_CRASH_RECOVERED",
                    failureSanitizer.toSafeDescription("WORKER_CRASH_RECOVERED", "WORKER_CRASH_RECOVERED")
            );
            callRepository.saveAndFlush(call);
            call.markQueued();
            callRepository.saveAndFlush(call);
            auditLogService.record(
                    "AUDIT_CALL",
                    call.getId().toString(),
                    "CALL_CRASH_RECOVERED",
                    workerId,
                    WORKER_ACTOR_ROLE,
                    Map.of("status", "PROCESSING"),
                    Map.of("status", "QUEUED", "attemptCount", call.getAttemptCount())
            );
        } else if (current == CallStatus.INGESTED) {
            call.markQueued();
            callRepository.saveAndFlush(call);
        }

        call.markProcessing(now);
        callRepository.saveAndFlush(call);
        return ClaimOutcome.claimed(call);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void commitSuccess(
            UUID callId,
            int expectedGeneration,
            int expectedAttemptCount,
            String workerId,
            CallAuditProcessor.ProcessingResult result
    ) {
        AuditCallEntity call = callRepository.findById(callId)
                .orElseThrow(() -> new IllegalStateException("Call disappeared before commit: " + callId));

        // Fencing check: refuse commit if generation or attemptCount moved on
        if (call.getProcessingGeneration() != expectedGeneration
                || call.getAttemptCount() != expectedAttemptCount
                || call.getStatus() != CallStatus.PROCESSING) {
            return;
        }

        Instant now = Instant.now();
        if (result.disposition() == CallAuditProcessor.ResultDisposition.COMPLETED) {
            call.markCompleted(result.complianceOutcome(), now);
        } else {
            String safeCode = failureSanitizer.sanitizeErrorCode(result.errorCode(), "HUMAN_REVIEW_REQUIRED");
            String safeDesc = failureSanitizer.toSafeDescription(safeCode, "HUMAN_REVIEW_REQUIRED");
            call.markNeedsHumanReview(result.complianceOutcome(), safeCode, safeDesc, now);
        }
        callRepository.saveAndFlush(call);

        Map<String, Object> afterState = new LinkedHashMap<>();
        afterState.put("status", call.getStatus().name());
        afterState.put("complianceOutcome", call.getComplianceOutcome().name());
        afterState.put("processingGeneration", call.getProcessingGeneration());
        afterState.put("attemptCount", call.getAttemptCount());

        auditLogService.record(
                "AUDIT_CALL",
                call.getId().toString(),
                "CALL_PROCESSED",
                workerId,
                WORKER_ACTOR_ROLE,
                Map.of("status", "PROCESSING"),
                afterState
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<DeadLetterJobEntity> commitFailure(
            UUID callId,
            int expectedGeneration,
            int expectedAttemptCount,
            String streamMessageId,
            String workerId,
            String errorCategory,
            String rawErrorCode,
            boolean retryable
    ) {
        AuditCallEntity call = callRepository.findById(callId)
                .orElseThrow(() -> new IllegalStateException("Call disappeared during failure handling: " + callId));

        // Fencing check: refuse stale worker mutation
        if (call.getProcessingGeneration() != expectedGeneration
                || call.getAttemptCount() != expectedAttemptCount
                || call.getStatus() != CallStatus.PROCESSING) {
            return Optional.empty();
        }

        Instant now = Instant.now();
        String safeCode = failureSanitizer.sanitizeErrorCode(rawErrorCode, errorCategory);
        String safeCategory = failureSanitizer.sanitizeErrorCode(errorCategory, "PROCESSING_ERROR");
        String safeDescription = failureSanitizer.toSafeDescription(safeCode, safeCategory);

        if (retryable && call.getAttemptCount() < properties.getMaxAttempts()) {
            long delayMs = computeBackoffWithJitterMs(call.getAttemptCount());
            Instant nextAttemptAt = now.plusMillis(delayMs);

            call.markRetryScheduled(safeCode, safeDescription);
            callRepository.saveAndFlush(call);

            outboxEventWriter.writeCallRetry(
                    call.getId(),
                    call.getTenantId(),
                    call.getSourceSystem(),
                    call.getProcessingGeneration(),
                    nextAttemptAt
            );

            auditLogService.record(
                    "AUDIT_CALL",
                    call.getId().toString(),
                    "CALL_RETRY_SCHEDULED",
                    workerId,
                    WORKER_ACTOR_ROLE,
                    Map.of("status", "PROCESSING"),
                    Map.of(
                            "status", "RETRY_SCHEDULED",
                            "attemptCount", call.getAttemptCount(),
                            "errorCode", safeCode,
                            "nextAttemptAt", nextAttemptAt.toString()
                    )
            );
            return Optional.empty();
        }

        DeadLetterJobEntity dlq = persistDeadLetter(
                call, streamMessageId, workerId, safeCategory, safeCode, now
        );
        return Optional.of(dlq);
    }

    private DeadLetterJobEntity persistDeadLetter(
            AuditCallEntity call,
            String streamMessageId,
            String workerId,
            String safeCategory,
            String safeCode,
            Instant now
    ) {
        String safeDescription = failureSanitizer.toSafeDescription(safeCode, safeCategory);
        call.markDeadLettered(safeCode, safeDescription);
        callRepository.saveAndFlush(call);

        Map<String, Object> dlqPayload = new LinkedHashMap<>();
        dlqPayload.put("callId", call.getId().toString());
        dlqPayload.put("tenantId", call.getTenantId());
        dlqPayload.put("sourceSystem", call.getSourceSystem());
        dlqPayload.put("externalCallId", call.getExternalCallId());
        dlqPayload.put("processingGeneration", call.getProcessingGeneration());
        dlqPayload.put("errorCode", safeCode);

        DeadLetterJobEntity dlq = new DeadLetterJobEntity(
                UUID.randomUUID(),
                call.getId(),
                streamMessageId,
                safeCategory,
                safeDescription,
                Math.max(1, call.getAttemptCount()),
                dlqPayload,
                now
        );
        dlqRepository.saveAndFlush(dlq);

        auditLogService.record(
                "AUDIT_CALL",
                call.getId().toString(),
                "CALL_DEAD_LETTERED",
                workerId,
                WORKER_ACTOR_ROLE,
                Map.of("status", "PROCESSING"),
                Map.of(
                        "status", "DEAD_LETTERED",
                        "dlqJobId", dlq.getId().toString(),
                        "errorCategory", safeCategory,
                        "errorCode", safeCode,
                        "attemptCount", dlq.getAttemptCount()
                )
        );
        return dlq;
    }

    private long computeBackoffWithJitterMs(int attemptCount) {
        long shift = Math.min(Math.max(0, attemptCount - 1), 6);
        long base = Math.min(properties.getInitialBackoffMs() * (1L << shift), properties.getMaxBackoffMs());
        long jitterRange = Math.max(1L, base / 10);
        long jitter = ThreadLocalRandom.current().nextLong(-jitterRange, jitterRange + 1);
        return Math.max(50L, base + jitter);
    }

    public record ClaimOutcome(
            ClaimStatus status,
            AuditCallEntity call,
            DeadLetterJobEntity deadLetterJob,
            String skipReason
    ) {
        public enum ClaimStatus {
            CLAIMED,
            SKIP_AND_ACK,
            DEAD_LETTERED
        }

        public static ClaimOutcome claimed(AuditCallEntity call) {
            return new ClaimOutcome(ClaimStatus.CLAIMED, call, null, null);
        }

        public static ClaimOutcome skip(String reason) {
            return new ClaimOutcome(ClaimStatus.SKIP_AND_ACK, null, null, reason);
        }

        public static ClaimOutcome deadLettered(DeadLetterJobEntity dlq) {
            return new ClaimOutcome(ClaimStatus.DEAD_LETTERED, null, dlq, null);
        }
    }
}
