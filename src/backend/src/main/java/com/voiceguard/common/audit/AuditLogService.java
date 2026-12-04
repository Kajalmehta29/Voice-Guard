package com.voiceguard.common.audit;

import com.voiceguard.common.CorrelationIdFilter;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;

@Service
public class AuditLogService {

    private final AuditLogRepository repository;

    public AuditLogService(AuditLogRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public AuditLogEntity record(
            String entityType,
            String entityId,
            String action,
            String actorId,
            String actorRole,
            Map<String, Object> beforeState,
            Map<String, Object> afterState
    ) {
        AuditLogEntity entry = new AuditLogEntity(
                entityType,
                entityId,
                action,
                actorId,
                actorRole,
                beforeState,
                afterState,
                MDC.get(CorrelationIdFilter.MDC_KEY),
                Instant.now()
        );
        return repository.save(entry);
    }
}
