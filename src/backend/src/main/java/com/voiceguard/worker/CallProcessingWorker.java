package com.voiceguard.worker;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Redis Streams consumer worker implementing at-least-once consumption with:
 * <ul>
 *   <li>PostgreSQL-backed optimistic-lock idempotent claiming and fencing tokens.</li>
 *   <li>Active Redis PEL idle-time lease renewal ({@code XCLAIM ... IDLE 0 JUSTID}) while healthy
 *       workers are executing so slow evaluations are not falsely reclaimed.</li>
 *   <li>Cursor-based {@code XAUTOCLAIM} recovery across large pending queues without starvation.</li>
 *   <li>Strict commit-before-{@code XACK}: Redis acknowledgment happens ONLY after PostgreSQL commits.</li>
 * </ul>
 */
@Service
public class CallProcessingWorker {

    private static final Logger log = LoggerFactory.getLogger(CallProcessingWorker.class);

    private final RedisStreamGateway streamGateway;
    private final CallProcessingTransactionHelper txHelper;
    private final CallAuditProcessor processor;
    private final WorkerHeartbeatService heartbeatService;
    private final WorkerProperties properties;

    private final AtomicReference<String> autoClaimCursor = new AtomicReference<>(RedisStreamGateway.CURSOR_START);
    private final ScheduledExecutorService leaseRenewer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "vg-lease-renewer");
        t.setDaemon(true);
        return t;
    });

    public CallProcessingWorker(
            RedisStreamGateway streamGateway,
            CallProcessingTransactionHelper txHelper,
            CallAuditProcessor processor,
            WorkerHeartbeatService heartbeatService,
            WorkerProperties properties
    ) {
        this.streamGateway = streamGateway;
        this.txHelper = txHelper;
        this.processor = processor;
        this.heartbeatService = heartbeatService;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${voiceguard.worker.worker-poll-ms:250}")
    public void scheduledPoll() {
        if (!properties.isSchedulingEnabled()) {
            return;
        }
        try {
            pollAndProcessOnce();
        } catch (Exception ex) {
            log.warn("Worker poll tick failed [workerId={}, error={}]",
                    properties.getWorkerId(), ex.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelayString = "${voiceguard.worker.claim-idle-ms:60000}")
    public void scheduledCrashRecovery() {
        if (!properties.isSchedulingEnabled()) {
            return;
        }
        try {
            reclaimAndProcessStalePending();
        } catch (Exception ex) {
            log.warn("Stale pending XAUTOCLAIM tick failed [workerId={}, error={}]",
                    properties.getWorkerId(), ex.getClass().getSimpleName());
        }
    }

    public int pollAndProcessOnce() {
        return pollAndProcessOnce(properties.getWorkerId());
    }

    public int pollAndProcessOnce(String consumerName) {
        List<StreamJobMessage> messages = streamGateway.readGroup(consumerName, properties.getWorkerBatchSize());
        int handled = 0;
        for (StreamJobMessage msg : messages) {
            processMessage(msg, consumerName, false);
            handled++;
        }
        return handled;
    }

    public int reclaimAndProcessStalePending() {
        return reclaimAndProcessStalePending(
                properties.getWorkerId(),
                Duration.ofMillis(properties.getClaimIdleMs()),
                properties.getAutoClaimBatchSize()
        );
    }

    public int reclaimAndProcessStalePending(String consumerName, Duration minIdle) {
        return reclaimAndProcessStalePending(consumerName, minIdle, properties.getAutoClaimBatchSize());
    }

    /**
     * Scans the Redis consumer-group PEL using cursor-based XAUTOCLAIM.
     * Advances the scan cursor across pages when fresh pending entries sit ahead of stale entries,
     * preventing starvation while bounding scan pages per invocation.
     */
    public int reclaimAndProcessStalePending(String consumerName, Duration minIdle, int batchSize) {
        int handled = 0;
        int pagesScanned = 0;
        int maxPages = Math.max(1, properties.getAutoClaimMaxScanPages());
        String cursor = autoClaimCursor.get();

        while (pagesScanned < maxPages) {
            RedisStreamGateway.AutoClaimBatch batch =
                    streamGateway.autoClaimStalePending(consumerName, minIdle, cursor, batchSize);
            pagesScanned++;
            cursor = batch.nextCursor();
            autoClaimCursor.set(cursor);

            for (StreamJobMessage msg : batch.messages()) {
                processMessage(msg, consumerName, true);
                handled++;
            }

            if (RedisStreamGateway.CURSOR_START.equals(cursor)) {
                break;
            }
            if (handled >= batchSize) {
                break;
            }
        }
        return handled;
    }

    public void resetAutoClaimCursor() {
        autoClaimCursor.set(RedisStreamGateway.CURSOR_START);
    }

    private void processMessage(StreamJobMessage msg, String workerId, boolean crashRecoveryMode) {
        String recordIdStr = msg.recordId() != null ? msg.recordId().getValue() : null;

        CallProcessingTransactionHelper.ClaimOutcome claim;
        try {
            claim = txHelper.claimForProcessing(
                    msg.callId(), msg.processingGeneration(), recordIdStr, workerId, crashRecoveryMode
            );
        } catch (OptimisticLockingFailureException conflict) {
            log.info("Skipping concurrent duplicate delivery [callId={}, recordId={}]", msg.callId(), recordIdStr);
            acknowledgeSafely(msg.recordId(), msg.callId());
            return;
        }

        if (claim.status() == CallProcessingTransactionHelper.ClaimOutcome.ClaimStatus.SKIP_AND_ACK) {
            log.debug("Skipping duplicate/stale Redis message [callId={}, reason={}, recordId={}]",
                    msg.callId(), claim.skipReason(), recordIdStr);
            acknowledgeSafely(msg.recordId(), msg.callId());
            return;
        }

        if (claim.status() == CallProcessingTransactionHelper.ClaimOutcome.ClaimStatus.DEAD_LETTERED) {
            publishToDlqStreamBestEffort(claim.deadLetterJob());
            heartbeatService.jobFailed();
            acknowledgeSafely(msg.recordId(), msg.callId());
            return;
        }

        var claimedCall = claim.call();
        int fencedAttempt = claimedCall.getAttemptCount();
        heartbeatService.jobStarted();

        ScheduledFuture<?> leaseTask = startLeaseRenewal(workerId, msg.recordId());
        try {
            CallAuditProcessor.ProcessingResult result = processor.process(claimedCall, fencedAttempt);
            // Commit outcome to PostgreSQL BEFORE calling XACK. If this throws, XACK is NOT called.
            txHelper.commitSuccess(
                    claimedCall.getId(),
                    claimedCall.getProcessingGeneration(),
                    fencedAttempt,
                    workerId,
                    result
            );
            heartbeatService.jobSucceeded();
            acknowledgeSafely(msg.recordId(), claimedCall.getId());
        } catch (TransientProcessingException transientEx) {
            Optional<DeadLetterJobEntity> dlq = txHelper.commitFailure(
                    claimedCall.getId(),
                    claimedCall.getProcessingGeneration(),
                    fencedAttempt,
                    recordIdStr,
                    workerId,
                    "TRANSIENT_FAILURE_EXHAUSTED",
                    transientEx.getErrorCode(),
                    true
            );
            dlq.ifPresent(this::publishToDlqStreamBestEffort);
            heartbeatService.jobFailed();
            acknowledgeSafely(msg.recordId(), claimedCall.getId());
        } catch (NonRetryableProcessingException nonRetryableEx) {
            Optional<DeadLetterJobEntity> dlq = txHelper.commitFailure(
                    claimedCall.getId(),
                    claimedCall.getProcessingGeneration(),
                    fencedAttempt,
                    recordIdStr,
                    workerId,
                    "NON_RETRYABLE_ERROR",
                    nonRetryableEx.getErrorCode(),
                    false
            );
            dlq.ifPresent(this::publishToDlqStreamBestEffort);
            heartbeatService.jobFailed();
            acknowledgeSafely(msg.recordId(), claimedCall.getId());
        } catch (RuntimeException unexpectedEx) {
            // If DB commit itself failed (DataAccessException / TransactionException), do NOT XACK:
            // leave the message pending in Redis PEL so crash recovery can redeliver once DB recovers.
            if (isPersistenceFailure(unexpectedEx)) {
                heartbeatService.jobFailed();
                log.error("PostgreSQL commit failed; leaving Redis message unacknowledged for recovery [callId={}, recordId={}, error={}]",
                        claimedCall.getId(), recordIdStr, unexpectedEx.getClass().getSimpleName());
                return;
            }
            Optional<DeadLetterJobEntity> dlq = txHelper.commitFailure(
                    claimedCall.getId(),
                    claimedCall.getProcessingGeneration(),
                    fencedAttempt,
                    recordIdStr,
                    workerId,
                    "UNEXPECTED_WORKER_ERROR",
                    unexpectedEx.getClass().getSimpleName(),
                    true
            );
            dlq.ifPresent(this::publishToDlqStreamBestEffort);
            heartbeatService.jobFailed();
            acknowledgeSafely(msg.recordId(), claimedCall.getId());
        } finally {
            if (leaseTask != null) {
                leaseTask.cancel(false);
            }
        }
    }

    private ScheduledFuture<?> startLeaseRenewal(String workerId, RecordId recordId) {
        if (recordId == null) {
            return null;
        }
        long intervalMs = Math.max(25L, properties.getLeaseRenewIntervalMs());
        return leaseRenewer.scheduleAtFixedRate(() -> {
            try {
                streamGateway.renewMessageLease(workerId, recordId);
            } catch (Exception ex) {
                log.warn("Processing lease renewal failed [workerId={}, recordId={}, error={}]",
                        workerId, recordId, ex.getClass().getSimpleName());
            }
        }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
    }

    private void acknowledgeSafely(RecordId recordId, Object callId) {
        try {
            streamGateway.acknowledge(recordId);
        } catch (Exception ex) {
            // PostgreSQL has already committed durably; redelivery will observe terminal DB state and XACK cleanly
            log.warn("Post-commit XACK failed; message will be deduplicated on redelivery [callId={}, recordId={}, error={}]",
                    callId, recordId, ex.getClass().getSimpleName());
        }
    }

    private boolean isPersistenceFailure(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            String name = current.getClass().getName();
            if (name.startsWith("org.springframework.dao.")
                    || name.startsWith("org.springframework.transaction.")
                    || name.startsWith("jakarta.persistence.")
                    || name.startsWith("java.sql.")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private void publishToDlqStreamBestEffort(DeadLetterJobEntity dlq) {
        if (dlq == null) {
            return;
        }
        try {
            streamGateway.publishDeadLetter(
                    dlq.getId(),
                    dlq.getCallId(),
                    dlq.getErrorCategory(),
                    dlq.getFailureReason(),
                    dlq.getAttemptCount()
            );
        } catch (Exception ex) {
            log.warn("Failed to mirror DLQ job to Redis stream [dlqJobId={}, callId={}, error={}]",
                    dlq.getId(), dlq.getCallId(), ex.getClass().getSimpleName());
        }
    }

    @PreDestroy
    public void shutdownLeaseRenewer() {
        leaseRenewer.shutdownNow();
    }
}
