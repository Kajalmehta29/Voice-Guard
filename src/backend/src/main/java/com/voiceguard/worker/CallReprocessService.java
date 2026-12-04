package com.voiceguard.worker;

import com.voiceguard.common.ApiException;
import com.voiceguard.common.audit.AuditLogService;
import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.outbox.OutboxEventWriter;
import com.voiceguard.security.AuthenticatedUser;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

@Service
public class CallReprocessService {

    private final AuditCallRepository callRepository;
    private final OutboxEventWriter outboxEventWriter;
    private final AuditLogService auditLogService;

    public CallReprocessService(
            AuditCallRepository callRepository,
            OutboxEventWriter outboxEventWriter,
            AuditLogService auditLogService
    ) {
        this.callRepository = callRepository;
        this.outboxEventWriter = outboxEventWriter;
        this.auditLogService = auditLogService;
    }

    @Transactional
    public ReprocessResponse reprocessCall(UUID callId, AuthenticatedUser actor) {
        AuditCallEntity call = callRepository.findById(callId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CALL_NOT_FOUND", "Call not found: " + callId));

        CallStatus previous = call.getStatus();
        if (previous != CallStatus.COMPLETED && previous != CallStatus.NEEDS_HUMAN_REVIEW) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CALL_NOT_REPROCESSABLE",
                    "Only COMPLETED or NEEDS_HUMAN_REVIEW calls can be manually reprocessed, current status: " + previous
            );
        }

        call.requeueForNextGeneration();
        callRepository.saveAndFlush(call);

        outboxEventWriter.writeCallRequeued(
                call.getId(),
                call.getTenantId(),
                call.getSourceSystem(),
                call.getProcessingGeneration()
        );

        auditLogService.record(
                "AUDIT_CALL",
                call.getId().toString(),
                "CALL_REPROCESS_REQUESTED",
                actor.username(),
                actor.role().name(),
                Map.of("status", previous.name()),
                Map.of("status", "QUEUED", "processingGeneration", call.getProcessingGeneration())
        );

        return new ReprocessResponse(
                call.getId(),
                call.getStatus(),
                call.getComplianceOutcome(),
                call.getProcessingGeneration()
        );
    }

    public record ReprocessResponse(
            UUID callId,
            CallStatus status,
            ComplianceOutcome complianceOutcome,
            int processingGeneration
    ) {
    }
}
