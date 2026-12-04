package com.voiceguard.ingestion;

import com.voiceguard.common.ApiException;
import com.voiceguard.common.audit.AuditLogService;
import com.voiceguard.ingestion.dto.CallDetailDto;
import com.voiceguard.ingestion.dto.CallSummaryDto;
import com.voiceguard.security.AuthenticatedUser;
import com.voiceguard.security.UserRole;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class CallQueryService {

    private static final int MAX_PAGE_SIZE = 100;

    private final AuditCallRepository callRepository;
    private final CallTurnRepository turnRepository;
    private final AuditLogService auditLogService;
    private final CallMetadataSanitizer metadataSanitizer;

    public CallQueryService(
            AuditCallRepository callRepository,
            CallTurnRepository turnRepository,
            AuditLogService auditLogService,
            CallMetadataSanitizer metadataSanitizer
    ) {
        this.callRepository = callRepository;
        this.turnRepository = turnRepository;
        this.auditLogService = auditLogService;
        this.metadataSanitizer = metadataSanitizer;
    }

    @Transactional(readOnly = true)
    public Page<CallSummaryDto> listCalls(int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        return callRepository.findAllByOrderByIngestedAtDesc(PageRequest.of(safePage, safeSize))
                .map(c -> new CallSummaryDto(
                        c.getId(),
                        c.getTenantId(),
                        c.getSourceSystem(),
                        c.getExternalCallId(),
                        c.getAgentId(),
                        c.getChannel(),
                        c.getStatus(),
                        c.getComplianceOutcome(),
                        c.getProcessingGeneration(),
                        c.getAttemptCount(),
                        c.getIngestedAt(),
                        c.getCompletedAt()
                ));
    }

    @Transactional
    public CallDetailDto getCallDetail(UUID callId, boolean includeRaw, AuthenticatedUser viewer) {
        if (includeRaw && viewer.role() != UserRole.ADMIN && viewer.role() != UserRole.REVIEWER) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "RAW_TRANSCRIPT_FORBIDDEN",
                    "Raw transcript access is restricted to ADMIN and REVIEWER roles"
            );
        }

        AuditCallEntity call = callRepository.findById(callId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CALL_NOT_FOUND", "Call not found: " + callId));

        if (includeRaw) {
            auditLogService.record(
                    "AUDIT_CALL",
                    call.getId().toString(),
                    "RAW_TRANSCRIPT_ACCESSED",
                    viewer.username(),
                    viewer.role().name(),
                    null,
                    Map.of("includeRaw", true, "rawPurged", call.getRawPurgedAt() != null)
            );
        }

        List<CallDetailDto.TurnDto> turns = turnRepository.findByCallIdOrderByTurnIndexAsc(call.getId())
                .stream()
                .map(t -> new CallDetailDto.TurnDto(
                        t.getTurnIndex(),
                        t.getSpeaker(),
                        t.getRedactedText(),
                        includeRaw ? t.getRawText() : null,
                        t.getTimestampMs()
                ))
                .toList();

        boolean privilegedViewer = viewer.role() == UserRole.ADMIN || viewer.role() == UserRole.REVIEWER;
        Map<String, Object> safeMetadata = metadataSanitizer.filterForViewer(call.getMetadataJson(), privilegedViewer);

        return new CallDetailDto(
                call.getId(),
                call.getTenantId(),
                call.getSourceSystem(),
                call.getExternalCallId(),
                call.getAgentId(),
                call.getChannel(),
                call.getStatus(),
                call.getComplianceOutcome(),
                call.getProcessingGeneration(),
                call.getAttemptCount(),
                safeMetadata,
                call.getCallStartedAt(),
                call.getCallEndedAt(),
                call.getIngestedAt(),
                call.getCompletedAt(),
                call.getRawPurgedAt(),
                includeRaw,
                turns
        );
    }
}
