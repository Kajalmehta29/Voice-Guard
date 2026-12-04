package com.voiceguard.worker;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "worker_heartbeats")
public class WorkerHeartbeatEntity {

    @Id
    @Column(name = "worker_id", nullable = false, length = 120)
    private String workerId;

    @Column(name = "hostname", nullable = false, length = 200)
    private String hostname;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    private WorkerStatus status;

    @Column(name = "active_jobs", nullable = false)
    private int activeJobs;

    @Column(name = "processed_count", nullable = false)
    private long processedCount;

    @Column(name = "failed_count", nullable = false)
    private long failedCount;

    @Column(name = "last_heartbeat_at", nullable = false)
    private Instant lastHeartbeatAt;

    protected WorkerHeartbeatEntity() {
    }

    public WorkerHeartbeatEntity(
            String workerId,
            String hostname,
            WorkerStatus status,
            int activeJobs,
            long processedCount,
            long failedCount,
            Instant lastHeartbeatAt
    ) {
        this.workerId = workerId;
        this.hostname = hostname;
        this.status = status;
        this.activeJobs = activeJobs;
        this.processedCount = processedCount;
        this.failedCount = failedCount;
        this.lastHeartbeatAt = lastHeartbeatAt;
    }

    public String getWorkerId() {
        return workerId;
    }

    public String getHostname() {
        return hostname;
    }

    public WorkerStatus getStatus() {
        return status;
    }

    public int getActiveJobs() {
        return activeJobs;
    }

    public long getProcessedCount() {
        return processedCount;
    }

    public long getFailedCount() {
        return failedCount;
    }

    public Instant getLastHeartbeatAt() {
        return lastHeartbeatAt;
    }

    public void update(WorkerStatus status, int activeJobs, long processedCount, long failedCount, Instant now) {
        this.status = status;
        this.activeJobs = Math.max(0, activeJobs);
        this.processedCount = Math.max(0, processedCount);
        this.failedCount = Math.max(0, failedCount);
        this.lastHeartbeatAt = now;
    }
}
