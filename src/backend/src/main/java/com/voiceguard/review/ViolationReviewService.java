package com.voiceguard.review;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.voiceguard.common.ApiException;
import com.voiceguard.common.audit.AuditLogService;
import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallTurnEntity;
import com.voiceguard.ingestion.CallTurnRepository;
import com.voiceguard.ingestion.Speaker;
import com.voiceguard.policy.aggregator.ReviewStatus;
import com.voiceguard.policy.aggregator.ViolationEntity;
import com.voiceguard.policy.aggregator.ViolationRepository;
import com.voiceguard.policy.deterministic.DetectionSource;
import com.voiceguard.policy.deterministic.EvidenceType;
import com.voiceguard.policy.registry.PolicyEntity;
import com.voiceguard.policy.registry.PolicyRepository;
import com.voiceguard.policy.registry.PolicySeverity;
import com.voiceguard.policy.registry.PolicyVersionEntity;
import com.voiceguard.policy.registry.PolicyVersionRepository;
import com.voiceguard.security.AuthenticatedUser;
import com.voiceguard.security.UserRole;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ViolationReviewService {

    private static final int MAX_PAGE_SIZE = 100;

    private final ViolationRepository violationRepository;
    private final ViolationReviewRepository reviewRepository;
    private final AuditCallRepository callRepository;
    private final CallTurnRepository turnRepository;
    private final PolicyRepository policyRepository;
    private final PolicyVersionRepository policyVersionRepository;
    private final AuditLogService auditLogService;

    public ViolationReviewService(
            ViolationRepository violationRepository,
            ViolationReviewRepository reviewRepository,
            AuditCallRepository callRepository,
            CallTurnRepository turnRepository,
            PolicyRepository policyRepository,
            PolicyVersionRepository policyVersionRepository,
            AuditLogService auditLogService
    ) {
        this.violationRepository = violationRepository;
        this.reviewRepository = reviewRepository;
        this.callRepository = callRepository;
        this.turnRepository = turnRepository;
        this.policyRepository = policyRepository;
        this.policyVersionRepository = policyVersionRepository;
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public Page<ViolationSummaryDto> listViolations(
            PolicySeverity severity,
            ReviewStatus reviewStatus,
            UUID policyId,
            DetectionSource detectionSource,
            UUID callId,
            int page,
            int size
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        PageRequest pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt"));

        Specification<ViolationEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (severity != null) {
                predicates.add(cb.equal(root.get("severity"), severity));
            }
            if (reviewStatus != null) {
                predicates.add(cb.equal(root.get("reviewStatus"), reviewStatus));
            }
            if (policyId != null) {
                predicates.add(cb.equal(root.get("policyId"), policyId));
            }
            if (detectionSource != null) {
                predicates.add(cb.equal(root.get("detectionSource"), detectionSource));
            }
            if (callId != null) {
                predicates.add(cb.equal(root.get("callId"), callId));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };

        Page<ViolationEntity> pageResult = violationRepository.findAll(spec, pageable);
        List<ViolationEntity> content = pageResult.getContent();

        Map<UUID, PolicyEntity> policies = new HashMap<>();
        Map<UUID, AuditCallEntity> calls = new HashMap<>();
        if (!content.isEmpty()) {
            for (PolicyEntity p : policyRepository.findAllById(
                    content.stream().map(ViolationEntity::getPolicyId).distinct().toList())) {
                policies.put(p.getId(), p);
            }
            for (AuditCallEntity c : callRepository.findAllById(
                    content.stream().map(ViolationEntity::getCallId).distinct().toList())) {
                calls.put(c.getId(), c);
            }
        }

        return pageResult.map(v -> {
            PolicyEntity policy = policies.get(v.getPolicyId());
            AuditCallEntity call = calls.get(v.getCallId());
            String policyName = policyVersionRepository.findByPolicyIdAndVersion(v.getPolicyId(), v.getPolicyVersion())
                    .map(PolicyVersionEntity::getName)
                    .orElse(policy != null ? policy.getCode() : "UNKNOWN_POLICY");
            return new ViolationSummaryDto(
                    v.getId(),
                    v.getCallId(),
                    call != null ? call.getExternalCallId() : null,
                    call != null ? call.getAgentId() : null,
                    v.getPolicyId(),
                    policy != null ? policy.getCode() : "UNKNOWN_POLICY",
                    policyName,
                    v.getPolicyVersionId(),
                    v.getPolicyVersion(),
                    v.getDetectionSource(),
                    v.getSeverity(),
                    v.getReviewStatus(),
                    v.getEvidenceType(),
                    v.getSummary(),
                    v.getRawModelScore(),
                    v.getEvidenceTurnIndex(),
                    v.getEvidenceSpeaker(),
                    v.getEvidenceQuote(),
                    v.getCreatedAt(),
                    v.getUpdatedAt()
            );
        });
    }

    @Transactional
    public ViolationDetailDto getViolationDetail(UUID violationId, boolean includeRaw, AuthenticatedUser viewer) {
        if (includeRaw && viewer.role() != UserRole.ADMIN && viewer.role() != UserRole.REVIEWER) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "RAW_TRANSCRIPT_FORBIDDEN",
                    "Raw transcript access is restricted to ADMIN and REVIEWER roles"
            );
        }

        ViolationEntity violation = violationRepository.findById(violationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "VIOLATION_NOT_FOUND", "Violation not found: " + violationId));

        AuditCallEntity call = callRepository.findById(violation.getCallId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "CALL_NOT_FOUND", "Parent call not found: " + violation.getCallId()));

        if (includeRaw) {
            auditLogService.record(
                    "VIOLATION",
                    violation.getId().toString(),
                    "RAW_TRANSCRIPT_ACCESSED",
                    viewer.username(),
                    viewer.role().name(),
                    null,
                    Map.of(
                            "callId", call.getId().toString(),
                            "includeRaw", true,
                            "rawPurged", call.getRawPurgedAt() != null
                    )
            );
        }

        return buildDetailDto(violation, call, includeRaw);
    }

    @Transactional
    public ViolationDetailDto submitReview(
            UUID violationId,
            SubmitReviewRequest request,
            AuthenticatedUser reviewer
    ) {
        if (request.newStatus() == ReviewStatus.OPEN) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_REVIEW_STATUS",
                    "Cannot transition a violation back to OPEN; choose IN_REVIEW, CONFIRMED, DISMISSED, ESCALATED, or RESOLVED"
            );
        }

        ViolationEntity violation = violationRepository.findById(violationId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "VIOLATION_NOT_FOUND", "Violation not found: " + violationId));

        AuditCallEntity call = callRepository.findById(violation.getCallId())
                .orElseThrow(() -> new ApiException(
                        HttpStatus.NOT_FOUND, "CALL_NOT_FOUND", "Parent call not found: " + violation.getCallId()));

        ReviewStatus previousStatus = violation.getReviewStatus();
        Instant now = Instant.now();
        String trimmedNote = request.resolutionNote().trim();

        ViolationReviewEntity review = new ViolationReviewEntity(
                UUID.randomUUID(),
                violation.getId(),
                reviewer.username(),
                reviewer.role().name(),
                previousStatus,
                request.newStatus(),
                trimmedNote,
                now
        );
        reviewRepository.save(review);

        violation.updateReviewStatus(request.newStatus(), now);
        violationRepository.saveAndFlush(violation);

        Map<String, Object> beforeState = Map.of("reviewStatus", previousStatus.name());
        Map<String, Object> afterState = new LinkedHashMap<>();
        afterState.put("reviewStatus", request.newStatus().name());
        afterState.put("reviewId", review.getId().toString());
        afterState.put("callId", violation.getCallId().toString());

        auditLogService.record(
                "VIOLATION",
                violation.getId().toString(),
                "VIOLATION_REVIEWED",
                reviewer.username(),
                reviewer.role().name(),
                beforeState,
                afterState
        );

        return buildDetailDto(violation, call, false);
    }

    private ViolationDetailDto buildDetailDto(ViolationEntity v, AuditCallEntity call, boolean includeRaw) {
        PolicyEntity policy = policyRepository.findById(v.getPolicyId()).orElse(null);
        PolicyVersionEntity policyVersion = policyVersionRepository
                .findByPolicyIdAndVersion(v.getPolicyId(), v.getPolicyVersion())
                .orElse(null);
        CallTurnEntity anchor = turnRepository
                .findByCallIdAndTurnIndex(v.getCallId(), v.getEvidenceTurnIndex())
                .orElse(null);

        AnchorTurnDto anchorDto = anchor != null
                ? new AnchorTurnDto(
                        anchor.getTurnIndex(),
                        anchor.getSpeaker(),
                        anchor.getRedactedText(),
                        includeRaw ? anchor.getRawText() : null,
                        anchor.getTimestampMs()
                )
                : null;

        List<ReviewEntryDto> reviews = reviewRepository.findByViolationIdOrderByCreatedAtAsc(v.getId())
                .stream()
                .map(r -> new ReviewEntryDto(
                        r.getId(),
                        r.getReviewerId(),
                        r.getReviewerRole(),
                        r.getPreviousStatus(),
                        r.getNewStatus(),
                        r.getResolutionNote(),
                        r.getCreatedAt()
                ))
                .toList();

        return new ViolationDetailDto(
                v.getId(),
                v.getCallId(),
                call.getExternalCallId(),
                call.getAgentId(),
                v.getPolicyId(),
                policy != null ? policy.getCode() : "UNKNOWN_POLICY",
                policyVersion != null ? policyVersion.getName() : "Unknown Policy",
                policyVersion != null ? policyVersion.getCategory() : "UNKNOWN",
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
                call.getRawPurgedAt(),
                includeRaw,
                anchorDto,
                reviews,
                v.getCreatedAt(),
                v.getUpdatedAt()
        );
    }

    public record SubmitReviewRequest(
            @NotNull(message = "newStatus is required")
            ReviewStatus newStatus,
            @NotBlank(message = "resolutionNote must not be blank")
            @Size(max = 2000, message = "resolutionNote must be at most 2000 characters")
            String resolutionNote
    ) {
    }

    public record ViolationSummaryDto(
            UUID violationId,
            UUID callId,
            String externalCallId,
            UUID agentId,
            UUID policyId,
            String policyCode,
            String policyName,
            UUID policyVersionId,
            int policyVersion,
            DetectionSource detectionSource,
            PolicySeverity severity,
            ReviewStatus reviewStatus,
            EvidenceType evidenceType,
            String summary,
            BigDecimal rawModelScore,
            int evidenceTurnIndex,
            Speaker evidenceSpeaker,
            String evidenceQuote,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    public record ViolationDetailDto(
            UUID violationId,
            UUID callId,
            String externalCallId,
            UUID agentId,
            UUID policyId,
            String policyCode,
            String policyName,
            String policyCategory,
            UUID policyVersionId,
            int policyVersion,
            DetectionSource detectionSource,
            PolicySeverity severity,
            ReviewStatus reviewStatus,
            EvidenceType evidenceType,
            String summary,
            String explanation,
            BigDecimal rawModelScore,
            int evidenceTurnIndex,
            Speaker evidenceSpeaker,
            Integer evidenceStartOffset,
            Integer evidenceEndOffset,
            String evidenceQuote,
            String fingerprintHash,
            Instant rawPurgedAt,
            boolean rawIncluded,
            AnchorTurnDto anchorTurn,
            List<ReviewEntryDto> reviews,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AnchorTurnDto(
            int turnIndex,
            Speaker speaker,
            String redactedText,
            String rawText,
            Long timestampMs
    ) {
    }

    public record ReviewEntryDto(
            UUID reviewId,
            String reviewerId,
            String reviewerRole,
            ReviewStatus previousStatus,
            ReviewStatus newStatus,
            String resolutionNote,
            Instant createdAt
    ) {
    }
}
