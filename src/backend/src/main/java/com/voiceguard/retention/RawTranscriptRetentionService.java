package com.voiceguard.retention;

import com.voiceguard.common.ApiException;
import com.voiceguard.common.audit.AuditLogService;
import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallTurnRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Enforces the configurable raw-transcript retention policy by nulling out {@code call_turns.raw_text}
 * and stamping {@code audit_calls.raw_purged_at} while preserving {@code redacted_text},
 * redacted violation quotes, execution snapshots, and immutable audit logs.
 */
@Service
@EnableConfigurationProperties(RetentionProperties.class)
public class RawTranscriptRetentionService {

    private static final Logger log = LoggerFactory.getLogger(RawTranscriptRetentionService.class);

    private final AuditCallRepository callRepository;
    private final CallTurnRepository turnRepository;
    private final AuditLogService auditLogService;
    private final RetentionProperties properties;

    public RawTranscriptRetentionService(
            AuditCallRepository callRepository,
            CallTurnRepository turnRepository,
            AuditLogService auditLogService,
            RetentionProperties properties
    ) {
        this.callRepository = callRepository;
        this.turnRepository = turnRepository;
        this.auditLogService = auditLogService;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${voiceguard.retention.purge-interval-ms:3600000}")
    public void scheduledPurge() {
        if (!properties.isSchedulingEnabled()) {
            return;
        }
        try {
            PurgeResultDto result = purgeExpiredRawTranscripts(
                    properties.getRawTranscriptRetentionDays(),
                    "retention-scheduler",
                    "SYSTEM_RETENTION",
                    false
            );
            if (result.purgedCalls() > 0) {
                log.info("Scheduled raw-transcript retention purge completed [purgedCalls={}, purgedTurns={}, cutoff={}]",
                        result.purgedCalls(), result.purgedTurns(), result.cutoff());
            }
        } catch (Exception ex) {
            log.warn("Scheduled raw-transcript retention purge failed [error={}]", ex.getClass().getSimpleName());
        }
    }

    @Transactional
    public PurgeResultDto purgeExpiredRawTranscripts(
            Integer olderThanDaysOverride,
            String actorId,
            String actorRole,
            boolean recordWhenZero
    ) {
        int retentionDays = olderThanDaysOverride != null
                ? olderThanDaysOverride
                : properties.getRawTranscriptRetentionDays();
        if (retentionDays < 0 || retentionDays > 3650) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_RETENTION_DAYS",
                    "olderThanDays must be between 0 and 3650"
            );
        }

        Instant now = Instant.now();
        Instant cutoff = retentionDays == 0 ? now : now.minus(retentionDays, ChronoUnit.DAYS);
        int batchSize = Math.max(1, properties.getPurgeBatchSize());

        int totalPurgedCalls = 0;
        int totalPurgedTurns = 0;

        while (true) {
            List<AuditCallEntity> batch = callRepository.findEligibleForRawPurge(cutoff, PageRequest.of(0, batchSize));
            if (batch.isEmpty()) {
                break;
            }
            List<UUID> callIds = batch.stream().map(AuditCallEntity::getId).toList();
            int clearedTurns = turnRepository.purgeRawTextByCallIds(callIds);
            for (AuditCallEntity call : batch) {
                call.markRawPurged(now);
            }
            callRepository.saveAllAndFlush(batch);
            totalPurgedCalls += batch.size();
            totalPurgedTurns += clearedTurns;
            if (batch.size() < batchSize) {
                break;
            }
        }

        if (totalPurgedCalls > 0 || recordWhenZero) {
            Map<String, Object> afterState = new LinkedHashMap<>();
            afterState.put("retentionDays", retentionDays);
            afterState.put("cutoff", cutoff.toString());
            afterState.put("purgedCalls", totalPurgedCalls);
            afterState.put("purgedTurns", totalPurgedTurns);
            auditLogService.record(
                    "RETENTION_POLICY",
                    "RAW_TRANSCRIPTS",
                    "RAW_TRANSCRIPTS_PURGED",
                    actorId,
                    actorRole,
                    null,
                    afterState
            );
        }

        return new PurgeResultDto(retentionDays, cutoff, totalPurgedCalls, totalPurgedTurns, now);
    }

    public record PurgeResultDto(
            int retentionDays,
            Instant cutoff,
            int purgedCalls,
            int purgedTurns,
            Instant executedAt
    ) {
    }
}
