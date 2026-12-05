package com.voiceguard.monitoring;

import com.voiceguard.ingestion.AuditCallRepository;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.outbox.OutboxEventRepository;
import com.voiceguard.outbox.OutboxStatus;
import com.voiceguard.worker.DeadLetterJobRepository;
import com.voiceguard.worker.DeadLetterStatus;
import com.voiceguard.worker.RedisStreamGateway;
import com.voiceguard.worker.WorkerHeartbeatEntity;
import com.voiceguard.worker.WorkerHeartbeatRepository;
import com.voiceguard.worker.WorkerProperties;
import com.voiceguard.worker.WorkerStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class MonitoringService {

    private final OutboxEventRepository outboxRepository;
    private final DeadLetterJobRepository dlqRepository;
    private final AuditCallRepository callRepository;
    private final WorkerHeartbeatRepository heartbeatRepository;
    private final RedisStreamGateway streamGateway;
    private final WorkerProperties workerProperties;
    private final JdbcTemplate jdbcTemplate;

    public MonitoringService(
            OutboxEventRepository outboxRepository,
            DeadLetterJobRepository dlqRepository,
            AuditCallRepository callRepository,
            WorkerHeartbeatRepository heartbeatRepository,
            RedisStreamGateway streamGateway,
            WorkerProperties workerProperties,
            JdbcTemplate jdbcTemplate
    ) {
        this.outboxRepository = outboxRepository;
        this.dlqRepository = dlqRepository;
        this.callRepository = callRepository;
        this.heartbeatRepository = heartbeatRepository;
        this.streamGateway = streamGateway;
        this.workerProperties = workerProperties;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public QueueMetricsDto getQueueMetrics() {
        long outboxPending = outboxRepository.countByStatus(OutboxStatus.PENDING);
        long outboxPublished = outboxRepository.countByStatus(OutboxStatus.PUBLISHED);
        long outboxFailed = outboxRepository.countByStatus(OutboxStatus.FAILED);

        long dlqOpen = dlqRepository.countByStatus(DeadLetterStatus.OPEN);
        long dlqRequeued = dlqRepository.countByStatus(DeadLetterStatus.REQUEUED);

        RedisStreamGateway.QueueDepthSnapshot redisDepth;
        boolean redisReachable = true;
        try {
            redisDepth = streamGateway.getQueueDepth();
        } catch (Exception ex) {
            redisReachable = false;
            redisDepth = new RedisStreamGateway.QueueDepthSnapshot(0L, 0L, 0L);
        }

        Map<String, Long> callsByStatus = new LinkedHashMap<>();
        for (CallStatus status : CallStatus.values()) {
            callsByStatus.put(status.name(), callRepository.countByStatus(status));
        }

        return new QueueMetricsDto(
                redisReachable,
                workerProperties.getStreamKey(),
                workerProperties.getConsumerGroup(),
                redisDepth.streamLength(),
                redisDepth.pendingCount(),
                redisDepth.dlqLength(),
                outboxPending,
                outboxPublished,
                outboxFailed,
                dlqOpen,
                dlqRequeued,
                callsByStatus,
                Instant.now()
        );
    }

    @Transactional(readOnly = true)
    public List<WorkerHeartbeatDto> getWorkers() {
        Instant staleThreshold = Instant.now().minusMillis(Math.max(15_000L, workerProperties.getHeartbeatMs() * 3L));
        List<WorkerHeartbeatEntity> workers = heartbeatRepository.findAllByOrderByLastHeartbeatAtDesc();
        return workers.stream()
                .map(w -> {
                    boolean stale = w.getStatus() == WorkerStatus.ACTIVE
                            && w.getLastHeartbeatAt().isBefore(staleThreshold);
                    return new WorkerHeartbeatDto(
                            w.getWorkerId(),
                            w.getHostname(),
                            w.getStatus(),
                            w.getActiveJobs(),
                            w.getProcessedCount(),
                            w.getFailedCount(),
                            w.getLastHeartbeatAt(),
                            stale
                    );
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public LatencyMetricsDto getLatencyMetrics() {
        LatencyStats stats = jdbcTemplate.queryForObject("""
                SELECT
                    COUNT(*) AS exec_count,
                    AVG(total_latency_ms) AS avg_total,
                    PERCENTILE_CONT(0.50) WITHIN GROUP (ORDER BY total_latency_ms) AS p50_total,
                    PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY total_latency_ms) AS p95_total,
                    PERCENTILE_CONT(0.99) WITHIN GROUP (ORDER BY total_latency_ms) AS p99_total,
                    AVG(ai_latency_ms) AS avg_ai,
                    PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY ai_latency_ms) AS p95_ai
                FROM audit_executions
                """, (rs, rowNum) -> new LatencyStats(
                rs.getLong("exec_count"),
                round2(rs.getObject("avg_total")),
                round2(rs.getObject("p50_total")),
                round2(rs.getObject("p95_total")),
                round2(rs.getObject("p99_total")),
                round2(rs.getObject("avg_ai")),
                round2(rs.getObject("p95_ai"))
        ));

        Map<String, Long> aiStatusBreakdown = new LinkedHashMap<>();
        jdbcTemplate.query("""
                SELECT ai_status, COUNT(*) AS cnt
                FROM audit_executions
                GROUP BY ai_status
                ORDER BY ai_status ASC
                """, rs -> {
            aiStatusBreakdown.put(rs.getString("ai_status"), rs.getLong("cnt"));
        });

        LatencyStats s = stats != null ? stats : new LatencyStats(0, null, null, null, null, null, null);
        return new LatencyMetricsDto(
                s.executionCount(),
                s.avgTotalLatencyMs(),
                s.p50TotalLatencyMs(),
                s.p95TotalLatencyMs(),
                s.p99TotalLatencyMs(),
                s.avgAiLatencyMs(),
                s.p95AiLatencyMs(),
                aiStatusBreakdown,
                Instant.now()
        );
    }

    private Double round2(Object val) {
        if (!(val instanceof Number n)) {
            return null;
        }
        return BigDecimal.valueOf(n.doubleValue()).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private record LatencyStats(
            long executionCount,
            Double avgTotalLatencyMs,
            Double p50TotalLatencyMs,
            Double p95TotalLatencyMs,
            Double p99TotalLatencyMs,
            Double avgAiLatencyMs,
            Double p95AiLatencyMs
    ) {
    }

    public record QueueMetricsDto(
            boolean redisReachable,
            String streamKey,
            String consumerGroup,
            long streamLength,
            long consumerGroupPending,
            long redisDlqStreamLength,
            long outboxPending,
            long outboxPublished,
            long outboxFailed,
            long dlqOpenJobs,
            long dlqRequeuedJobs,
            Map<String, Long> callsByStatus,
            Instant capturedAt
    ) {
    }

    public record WorkerHeartbeatDto(
            String workerId,
            String hostname,
            WorkerStatus status,
            int activeJobs,
            long processedCount,
            long failedCount,
            Instant lastHeartbeatAt,
            boolean stale
    ) {
    }

    public record LatencyMetricsDto(
            long executionCount,
            Double avgTotalLatencyMs,
            Double p50TotalLatencyMs,
            Double p95TotalLatencyMs,
            Double p99TotalLatencyMs,
            Double avgAiLatencyMs,
            Double p95AiLatencyMs,
            Map<String, Long> aiStatusBreakdown,
            Instant capturedAt
    ) {
    }
}
