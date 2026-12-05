package com.voiceguard.ingestion;

import com.voiceguard.common.ApiException;
import com.voiceguard.common.audit.AuditLogService;
import com.voiceguard.ingestion.dto.CallDetailDto;
import com.voiceguard.ingestion.dto.CallSummaryDto;
import com.voiceguard.policy.aggregator.AuditExecutionRepository;
import com.voiceguard.policy.aggregator.ViolationEntity;
import com.voiceguard.policy.aggregator.ViolationRepository;
import com.voiceguard.policy.registry.PolicyEntity;
import com.voiceguard.policy.registry.PolicyRepository;
import com.voiceguard.policy.registry.PolicyVersionEntity;
import com.voiceguard.policy.registry.PolicyVersionRepository;
import com.voiceguard.security.AuthenticatedUser;
import com.voiceguard.security.UserRole;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class CallQueryService {

    private static final int MAX_PAGE_SIZE = 100;

    private final AuditCallRepository callRepository;
    private final CallTurnRepository turnRepository;
    private final AuditExecutionRepository executionRepository;
    private final ViolationRepository violationRepository;
    private final PolicyRepository policyRepository;
    private final PolicyVersionRepository policyVersionRepository;
    private final AuditLogService auditLogService;
    private final CallMetadataSanitizer metadataSanitizer;

    public CallQueryService(
            AuditCallRepository callRepository,
            CallTurnRepository turnRepository,
            AuditExecutionRepository executionRepository,
            ViolationRepository violationRepository,
            PolicyRepository policyRepository,
            PolicyVersionRepository policyVersionRepository,
            AuditLogService auditLogService,
            CallMetadataSanitizer metadataSanitizer
    ) {
        this.callRepository = callRepository;
        this.turnRepository = turnRepository;
        this.executionRepository = executionRepository;
        this.violationRepository = violationRepository;
        this.policyRepository = policyRepository;
        this.policyVersionRepository = policyVersionRepository;
        this.auditLogService = auditLogService;
        this.metadataSanitizer = metadataSanitizer;
    }

    @Transactional(readOnly = true)
    public Page<CallSummaryDto> listCalls(int page, int size) {
        return listCalls(null, null, null, null, page, size);
    }

    @Transactional(readOnly = true)
    public Page<CallSummaryDto> listCalls(
            CallStatus status,
            ComplianceOutcome outcome,
            UUID agentId,
            String search,
            int page,
            int size
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        PageRequest pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "ingestedAt"));

        Specification<AuditCallEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (outcome != null) {
                predicates.add(cb.equal(root.get("complianceOutcome"), outcome));
            }
            if (agentId != null) {
                predicates.add(cb.equal(root.get("agentId"), agentId));
            }
            if (search != null && !search.isBlank()) {
                String pattern = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.like(cb.lower(root.get("externalCallId")), pattern));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };

        return callRepository.findAll(spec, pageable)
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

        List<CallDetailDto.ExecutionDto> executions = executionRepository.findByCallIdOrderByStartedAtDesc(call.getId())
                .stream()
                .map(e -> new CallDetailDto.ExecutionDto(
                        e.getId(),
                        e.getProcessingGeneration(),
                        e.getAttemptNumber(),
                        e.getWorkerId(),
                        e.getEvaluatorVersion(),
                        e.getPolicyBundleSha256(),
                        e.getPolicyBundleSnapshotJson(),
                        e.getDeterministicStatus(),
                        e.getAiStatus(),
                        e.getAiProvider(),
                        e.getAiModelId(),
                        e.getAiLatencyMs(),
                        e.getTotalLatencyMs(),
                        e.getValidationErrorsJson() != null ? e.getValidationErrorsJson() : List.of(),
                        e.getEvaluatedAt(),
                        e.getStartedAt(),
                        e.getFinishedAt()
                ))
                .toList();

        List<ViolationEntity> violationEntities = violationRepository.findByCallIdOrderByCreatedAtAsc(call.getId());
        Map<UUID, String> policyCodes = new HashMap<>();
        Map<UUID, String> policyVersionNames = new HashMap<>();
        if (!violationEntities.isEmpty()) {
            for (PolicyEntity p : policyRepository.findAllById(
                    violationEntities.stream().map(ViolationEntity::getPolicyId).distinct().toList())) {
                policyCodes.put(p.getId(), p.getCode());
            }
            for (ViolationEntity v : violationEntities) {
                policyVersionNames.computeIfAbsent(v.getPolicyVersionId(), vid ->
                        policyVersionRepository.findByPolicyIdAndVersion(v.getPolicyId(), v.getPolicyVersion())
                                .map(PolicyVersionEntity::getName)
                                .orElse(policyCodes.getOrDefault(v.getPolicyId(), "UNKNOWN_POLICY"))
                );
            }
        }

        List<CallDetailDto.ViolationDto> violations = violationEntities.stream()
                .map(v -> new CallDetailDto.ViolationDto(
                        v.getId(),
                        v.getPolicyId(),
                        policyCodes.getOrDefault(v.getPolicyId(), "UNKNOWN_POLICY"),
                        policyVersionNames.getOrDefault(v.getPolicyVersionId(), "Unknown Policy"),
                        v.getPolicyVersionId(),
                        v.getPolicyVersion(),
                        v.getDetectionSource(),
                        v.getSeverity(),
                        v.getReviewStatus(),
                        v.getEvidenceType(),
                        v.getSummary(),
                        v.getExplanation(),
                        v.getRawModelScore(),
                        v.getEvidenceTurnIndex(),
                        v.getEvidenceSpeaker(),
                        v.getEvidenceStartOffset(),
                        v.getEvidenceEndOffset(),
                        v.getEvidenceQuote(),
                        v.getFingerprintHash(),
                        v.getCreatedAt(),
                        v.getUpdatedAt()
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
                call.getLastErrorCode(),
                call.getLastErrorMessage(),
                safeMetadata,
                call.getCallStartedAt(),
                call.getCallEndedAt(),
                call.getIngestedAt(),
                call.getCompletedAt(),
                call.getRawPurgedAt(),
                includeRaw,
                turns,
                executions,
                violations
        );
    }
}
