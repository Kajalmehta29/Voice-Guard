package com.voiceguard.review;

import com.voiceguard.common.PageResponse;
import com.voiceguard.policy.aggregator.ReviewStatus;
import com.voiceguard.policy.deterministic.DetectionSource;
import com.voiceguard.policy.registry.PolicySeverity;
import com.voiceguard.security.AuthenticatedUser;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/violations")
public class ViolationController {

    private final ViolationReviewService reviewService;

    public ViolationController(ViolationReviewService reviewService) {
        this.reviewService = reviewService;
    }

    @GetMapping
    public PageResponse<ViolationReviewService.ViolationSummaryDto> listViolations(
            @RequestParam(required = false) PolicySeverity severity,
            @RequestParam(required = false) ReviewStatus reviewStatus,
            @RequestParam(required = false) UUID policyId,
            @RequestParam(required = false) DetectionSource detectionSource,
            @RequestParam(required = false) UUID callId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return PageResponse.from(reviewService.listViolations(
                severity, reviewStatus, policyId, detectionSource, callId, page, size
        ));
    }

    @GetMapping("/{violationId}")
    public ViolationReviewService.ViolationDetailDto getViolation(
            @PathVariable UUID violationId,
            @RequestParam(defaultValue = "false") boolean includeRaw,
            @AuthenticationPrincipal AuthenticatedUser viewer
    ) {
        return reviewService.getViolationDetail(violationId, includeRaw, viewer);
    }

    @PostMapping("/{violationId}/reviews")
    public ResponseEntity<ViolationReviewService.ViolationDetailDto> submitReview(
            @PathVariable UUID violationId,
            @Valid @RequestBody ViolationReviewService.SubmitReviewRequest request,
            @AuthenticationPrincipal AuthenticatedUser reviewer
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(reviewService.submitReview(violationId, request, reviewer));
    }
}
