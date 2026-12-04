package com.voiceguard.worker;

import com.voiceguard.common.ApiException;
import com.voiceguard.common.audit.AuditLogService;
import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.outbox.OutboxEventWriter;
import com.voiceguard.security.AuthenticatedUser;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Service
public class DeadLetterService {

    private static final int MAX_PAGE_SIZE = 100;

    private final DeadLetterJobRepository dlqRepository;
    private final AuditCallRepository callRepository;
    private final OutboxEventWriter outboxEventWriter;
    private final AuditLogService auditLogService;
    private final SafeFailureReasonSanitizer failureSanitizer;

    public DeadLetterService(
            DeadLetterJobRepository dlqRepository,
            AuditCallRepository callRepository,
            OutboxEventWriter outboxEventWriter,
            AuditLogService auditLogService,
            SafeFailureReasonSanitizer failureSanitizer
    ) {
        this.dlqRepository = dlqRepository;
        this.callRepository = callRepository;
        this.outboxEventWriter = outboxEventWriter;
        this.auditLogService = auditLogService;
        this.failureSanitizer = failureSanitizer;
    }

    @Transactional(readOnly = true)
    public Page<DeadLetterJobDto> listJobs(DeadLetterStatus status, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        PageRequest pageable = PageRequest.of(safePage, safeSize);
        Page<DeadLetterJobEntity> entities = status != null
                ? dlqRepository.findByStatusOrderByCreatedAtDesc(status, pageable)
                : dlqRepository.findAllByOrderByCreatedAtDesc(pageable);
        return entities.map(this::toDto);
    }

    @Transactional
    public DeadLetterJobDto requeue(UUID jobId, AuthenticatedUser actor) {
        DeadLetterJobEntity job = dlqRepository.findById(jobId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "DLQ_JOB_NOT_FOUND", "Dead-letter job not found: " + jobId));

        if (job.getStatus() != DeadLetterStatus.OPEN) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "DLQ_JOB_NOT_OPEN",
                    "Dead-letter job cannot be requeued from status: " + job.getStatus()
            );
        }

        AuditCallEntity call = callRepository.findById(job.getCallId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CALL_NOT_FOUND", "Linked call not found: " + job.getCallId()));

        if (call.getStatus() != CallStatus.DEAD_LETTERED) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CALL_NOT_DEAD_LETTERED",
                    "Call must be in DEAD_LETTERED status to requeue from DLQ, current status: " + call.getStatus()
            );
        }

        Instant now = Instant.now();
        job.markRequeued(actor.username(), now);
        dlqRepository.saveAndFlush(job);

        call.requeueForNextGeneration();
        callRepository.saveAndFlush(call);

        outboxEventWriter.writeCallRequeued(
                call.getId(),
                call.getTenantId(),
                call.getSourceSystem(),
                call.getProcessingGeneration()
        );

        auditLogService.record(
                "DEAD_LETTER_JOB",
                job.getId().toString(),
                "DLQ_JOB_REQUEUED",
                actor.username(),
                actor.role().name(),
                Map.of("dlqStatus", "OPEN", "callStatus", "DEAD_LETTERED"),
                Map.of(
                        "dlqStatus", "REQUEUED",
                        "callId", call.getId().toString(),
                        "callStatus", "QUEUED",
                        "processingGeneration", call.getProcessingGeneration()
                )
        );

        return toDto(job);
    }

    private DeadLetterJobDto toDto(DeadLetterJobEntity entity) {
        return new DeadLetterJobDto(
                entity.getId(),
                entity.getCallId(),
                entity.getStreamMessageId(),
                entity.getErrorCategory(),
                failureSanitizer.redactForDisplay(entity.getFailureReason()),
                entity.getAttemptCount(),
                entity.getStatus(),
                entity.getCreatedAt(),
                entity.getRequeuedAt(),
                entity.getRequeuedBy()
        );
    }

    public record DeadLetterJobDto(
            UUID id,
            UUID callId,
            String streamMessageId,
            String errorCategory,
            String failureReason,
            int attemptCount,
            DeadLetterStatus status,
            Instant createdAt,
            Instant requeuedAt,
            String requeuedBy
    ) {
    }
}
