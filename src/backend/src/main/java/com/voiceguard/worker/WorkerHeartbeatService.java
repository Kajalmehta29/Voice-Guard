package com.voiceguard.worker;

import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetAddress;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class WorkerHeartbeatService {

    private final WorkerHeartbeatRepository repository;
    private final WorkerProperties properties;
    private final String hostname;
    private final AtomicInteger activeJobs = new AtomicInteger(0);
    private final AtomicLong processedCount = new AtomicLong(0);
    private final AtomicLong failedCount = new AtomicLong(0);

    public WorkerHeartbeatService(WorkerHeartbeatRepository repository, WorkerProperties properties) {
        this.repository = repository;
        this.properties = properties;
        this.hostname = resolveHostname();
    }

    @Scheduled(fixedDelayString = "${voiceguard.worker.heartbeat-ms:10000}")
    public void scheduledHeartbeat() {
        if (!properties.isSchedulingEnabled()) {
            return;
        }
        recordHeartbeat(WorkerStatus.ACTIVE);
    }

    @Transactional
    public WorkerHeartbeatEntity recordHeartbeat(WorkerStatus status) {
        Instant now = Instant.now();
        WorkerHeartbeatEntity entity = repository.findById(properties.getWorkerId())
                .orElseGet(() -> new WorkerHeartbeatEntity(
                        properties.getWorkerId(),
                        hostname,
                        status,
                        activeJobs.get(),
                        processedCount.get(),
                        failedCount.get(),
                        now
                ));
        entity.update(status, activeJobs.get(), processedCount.get(), failedCount.get(), now);
        return repository.save(entity);
    }

    public void jobStarted() {
        activeJobs.incrementAndGet();
    }

    public void jobSucceeded() {
        activeJobs.updateAndGet(v -> Math.max(0, v - 1));
        processedCount.incrementAndGet();
    }

    public void jobFailed() {
        activeJobs.updateAndGet(v -> Math.max(0, v - 1));
        failedCount.incrementAndGet();
    }

    @PreDestroy
    public void onShutdown() {
        if (!properties.isSchedulingEnabled()) {
            return;
        }
        try {
            recordHeartbeat(WorkerStatus.STOPPED);
        } catch (Exception ignored) {
            // Shutdown best-effort
        }
    }

    private String resolveHostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception ex) {
            return "unknown-host";
        }
    }
}
