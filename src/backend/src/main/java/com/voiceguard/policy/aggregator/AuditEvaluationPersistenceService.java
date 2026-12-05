package com.voiceguard.policy.aggregator;

import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.policy.validation.ValidatedFinding;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Durably persists an {@link AuditExecutionEntity} snapshot and its validated
 * {@link ValidatedFinding} rows inside a fenced {@code REQUIRES_NEW} transaction.
 *
 * <p>Uses the call's {@code (processingGeneration, attemptCount, PROCESSING)} fencing token
 * so a stale worker waking up after crash recovery cannot write stale executions or violations,
 * and relies on {@code ON CONFLICT DO NOTHING} on the violation fingerprint constraint for
 * strict idempotency across retries and reprocessing generations.
 */
@Component
public class AuditEvaluationPersistenceService {

    private static final Logger log = LoggerFactory.getLogger(AuditEvaluationPersistenceService.class);

    private final AuditCallRepository callRepository;
    private final AuditExecutionRepository executionRepository;
    private final ViolationRepository violationRepository;

    public AuditEvaluationPersistenceService(
            AuditCallRepository callRepository,
            AuditExecutionRepository executionRepository,
            ViolationRepository violationRepository
    ) {
        this.callRepository = callRepository;
        this.executionRepository = executionRepository;
        this.violationRepository = violationRepository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean persistExecutionAndFindings(
            UUID callId,
            int expectedGeneration,
            int expectedAttemptNumber,
            AuditExecutionEntity execution,
            List<ValidatedFinding> findings
    ) {
        Optional<AuditCallEntity> opt = callRepository.findById(callId);
        if (opt.isEmpty()) {
            return false;
        }
        AuditCallEntity current = opt.get();
        if (current.getProcessingGeneration() != expectedGeneration
                || current.getAttemptCount() != expectedAttemptNumber
                || current.getStatus() != CallStatus.PROCESSING) {
            log.info("Skipping fenced audit persistence for stale worker [callId={}, expectedGen={}, actualGen={}, expectedAttempt={}, actualAttempt={}]",
                    callId, expectedGeneration, current.getProcessingGeneration(),
                    expectedAttemptNumber, current.getAttemptCount());
            return false;
        }

        if (!executionRepository.existsByCallIdAndProcessingGenerationAndAttemptNumber(
                callId, expectedGeneration, expectedAttemptNumber)) {
            executionRepository.saveAndFlush(execution);
        }

        Instant now = Instant.now();
        for (ValidatedFinding f : findings) {
            violationRepository.insertIfAbsent(
                    UUID.randomUUID(),
                    f.callId(),
                    f.policyId(),
                    f.policyVersionId(),
                    f.policyVersion(),
                    f.detectionSource().name(),
                    f.severity().name(),
                    f.evidenceType().name(),
                    f.summary(),
                    f.explanation(),
                    f.rawModelScore(),
                    f.evidenceTurnIndex(),
                    f.evidenceSpeaker().name(),
                    f.evidenceStartOffset(),
                    f.evidenceEndOffset(),
                    f.evidenceQuote(),
                    f.fingerprintHash(),
                    now
            );
        }
        return true;
    }
}
