package com.voiceguard.monitoring;

import com.voiceguard.common.PageResponse;
import com.voiceguard.common.audit.AuditLogEntity;
import com.voiceguard.common.audit.AuditLogRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/audit-logs")
public class AuditLogQueryController {

    private static final int MAX_PAGE_SIZE = 100;

    private final AuditLogRepository auditLogRepository;

    public AuditLogQueryController(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    @GetMapping
    public PageResponse<AuditLogDto> listAuditLogs(
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) String entityId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String actorRole,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);

        Page<AuditLogEntity> results = auditLogRepository.findFiltered(
                normalize(entityType),
                normalize(entityId),
                normalize(action),
                normalize(actorRole),
                PageRequest.of(safePage, safeSize)
        );

        return PageResponse.from(results.map(a -> new AuditLogDto(
                a.getId(),
                a.getEntityType(),
                a.getEntityId(),
                a.getAction(),
                a.getActorId(),
                a.getActorRole(),
                a.getBeforeStateJson(),
                a.getAfterStateJson(),
                a.getCorrelationId(),
                a.getCreatedAt()
        )));
    }

    private String normalize(String value) {
        return (value == null || value.isBlank()) ? "" : value.trim();
    }

    public record AuditLogDto(
            Long id,
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorRole,
            Map<String, Object> beforeState,
            Map<String, Object> afterState,
            String correlationId,
            Instant createdAt
    ) {
    }
}
