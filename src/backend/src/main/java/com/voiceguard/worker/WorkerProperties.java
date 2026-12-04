package com.voiceguard.worker;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.InetAddress;
import java.util.UUID;

/**
 * Worker runtime and crash-recovery timing configuration.
 *
 * <p>Timing hierarchy invariant enforced at startup:
 * {@code leaseRenewIntervalMs < claimIdleMs} and
 * {@code llmTimeoutMs <= maxProcessingDurationMs < claimIdleMs}.
 *
 * <p>Healthy long-running workers also actively renew their Redis PEL idle timer every
 * {@code leaseRenewIntervalMs} via {@code XCLAIM ... IDLE 0 JUSTID} while executing, preventing
 * false crash recovery even under slow evaluations.
 */
@ConfigurationProperties(prefix = "voiceguard.worker")
public class WorkerProperties {

    private String streamKey = "voiceguard:audit:stream";
    private String dlqStreamKey = "voiceguard:audit:dlq";
    private String consumerGroup = "voiceguard-audit-workers";
    private String workerId = defaultWorkerId();
    private boolean schedulingEnabled = true;
    private int outboxBatchSize = 50;
    private long outboxPollMs = 500;
    private int workerBatchSize = 10;
    private long workerPollMs = 250;
    private long llmTimeoutMs = 15_000;
    private long maxProcessingDurationMs = 45_000;
    private long leaseRenewIntervalMs = 10_000;
    private long claimIdleMs = 60_000;
    private int autoClaimBatchSize = 10;
    private int autoClaimMaxScanPages = 25;
    private long heartbeatMs = 10_000;
    private int maxAttempts = 3;
    private long initialBackoffMs = 2_000;
    private long maxBackoffMs = 30_000;

    @PostConstruct
    public void validateTimingInvariants() {
        if (llmTimeoutMs <= 0 || maxProcessingDurationMs <= 0 || claimIdleMs <= 0 || leaseRenewIntervalMs <= 0) {
            throw new IllegalStateException("Worker timing intervals must all be positive");
        }
        if (maxProcessingDurationMs < llmTimeoutMs) {
            throw new IllegalStateException(
                    "voiceguard.worker.max-processing-duration-ms (" + maxProcessingDurationMs
                            + ") must be >= llm-timeout-ms (" + llmTimeoutMs + ")"
            );
        }
        if (claimIdleMs <= maxProcessingDurationMs) {
            throw new IllegalStateException(
                    "voiceguard.worker.claim-idle-ms (" + claimIdleMs
                            + ") must be strictly greater than max-processing-duration-ms (" + maxProcessingDurationMs + ")"
            );
        }
        if (leaseRenewIntervalMs >= claimIdleMs) {
            throw new IllegalStateException(
                    "voiceguard.worker.lease-renew-interval-ms (" + leaseRenewIntervalMs
                            + ") must be strictly less than claim-idle-ms (" + claimIdleMs + ")"
            );
        }
    }

    private static String defaultWorkerId() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception ex) {
            host = "local";
        }
        return "worker-" + host + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    public String getStreamKey() {
        return streamKey;
    }

    public void setStreamKey(String streamKey) {
        this.streamKey = streamKey;
    }

    public String getDlqStreamKey() {
        return dlqStreamKey;
    }

    public void setDlqStreamKey(String dlqStreamKey) {
        this.dlqStreamKey = dlqStreamKey;
    }

    public String getConsumerGroup() {
        return consumerGroup;
    }

    public void setConsumerGroup(String consumerGroup) {
        this.consumerGroup = consumerGroup;
    }

    public String getWorkerId() {
        return workerId;
    }

    public void setWorkerId(String workerId) {
        this.workerId = workerId;
    }

    public boolean isSchedulingEnabled() {
        return schedulingEnabled;
    }

    public void setSchedulingEnabled(boolean schedulingEnabled) {
        this.schedulingEnabled = schedulingEnabled;
    }

    public int getOutboxBatchSize() {
        return outboxBatchSize;
    }

    public void setOutboxBatchSize(int outboxBatchSize) {
        this.outboxBatchSize = outboxBatchSize;
    }

    public long getOutboxPollMs() {
        return outboxPollMs;
    }

    public void setOutboxPollMs(long outboxPollMs) {
        this.outboxPollMs = outboxPollMs;
    }

    public int getWorkerBatchSize() {
        return workerBatchSize;
    }

    public void setWorkerBatchSize(int workerBatchSize) {
        this.workerBatchSize = workerBatchSize;
    }

    public long getWorkerPollMs() {
        return workerPollMs;
    }

    public void setWorkerPollMs(long workerPollMs) {
        this.workerPollMs = workerPollMs;
    }

    public long getLlmTimeoutMs() {
        return llmTimeoutMs;
    }

    public void setLlmTimeoutMs(long llmTimeoutMs) {
        this.llmTimeoutMs = llmTimeoutMs;
    }

    public long getMaxProcessingDurationMs() {
        return maxProcessingDurationMs;
    }

    public void setMaxProcessingDurationMs(long maxProcessingDurationMs) {
        this.maxProcessingDurationMs = maxProcessingDurationMs;
    }

    public long getLeaseRenewIntervalMs() {
        return leaseRenewIntervalMs;
    }

    public void setLeaseRenewIntervalMs(long leaseRenewIntervalMs) {
        this.leaseRenewIntervalMs = leaseRenewIntervalMs;
    }

    public long getClaimIdleMs() {
        return claimIdleMs;
    }

    public void setClaimIdleMs(long claimIdleMs) {
        this.claimIdleMs = claimIdleMs;
    }

    public int getAutoClaimBatchSize() {
        return autoClaimBatchSize;
    }

    public void setAutoClaimBatchSize(int autoClaimBatchSize) {
        this.autoClaimBatchSize = autoClaimBatchSize;
    }

    public int getAutoClaimMaxScanPages() {
        return autoClaimMaxScanPages;
    }

    public void setAutoClaimMaxScanPages(int autoClaimMaxScanPages) {
        this.autoClaimMaxScanPages = autoClaimMaxScanPages;
    }

    public long getHeartbeatMs() {
        return heartbeatMs;
    }

    public void setHeartbeatMs(long heartbeatMs) {
        this.heartbeatMs = heartbeatMs;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public long getInitialBackoffMs() {
        return initialBackoffMs;
    }

    public void setInitialBackoffMs(long initialBackoffMs) {
        this.initialBackoffMs = initialBackoffMs;
    }

    public long getMaxBackoffMs() {
        return maxBackoffMs;
    }

    public void setMaxBackoffMs(long maxBackoffMs) {
        this.maxBackoffMs = maxBackoffMs;
    }
}
