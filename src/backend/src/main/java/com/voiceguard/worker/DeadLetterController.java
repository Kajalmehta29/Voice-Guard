package com.voiceguard.worker;

import com.voiceguard.common.PageResponse;
import com.voiceguard.security.AuthenticatedUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/monitoring/dlq")
public class DeadLetterController {

    private final DeadLetterService deadLetterService;

    public DeadLetterController(DeadLetterService deadLetterService) {
        this.deadLetterService = deadLetterService;
    }

    @GetMapping
    public PageResponse<DeadLetterService.DeadLetterJobDto> listDlqJobs(
            @RequestParam(required = false) DeadLetterStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return PageResponse.from(deadLetterService.listJobs(status, page, size));
    }

    @PostMapping("/{jobId}/requeue")
    public DeadLetterService.DeadLetterJobDto requeueDlqJob(
            @PathVariable UUID jobId,
            @AuthenticationPrincipal AuthenticatedUser actor
    ) {
        return deadLetterService.requeue(jobId, actor);
    }
}
