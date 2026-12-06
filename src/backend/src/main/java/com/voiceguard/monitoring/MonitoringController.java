package com.voiceguard.monitoring;

import com.voiceguard.retention.RawTranscriptRetentionService;
import com.voiceguard.security.AuthenticatedUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/v1/monitoring")
public class MonitoringController {

    private final MonitoringService monitoringService;
    private final RawTranscriptRetentionService retentionService;

    public MonitoringController(
            MonitoringService monitoringService,
            RawTranscriptRetentionService retentionService
    ) {
        this.monitoringService = monitoringService;
        this.retentionService = retentionService;
    }

    @GetMapping("/queue")
    public MonitoringService.QueueMetricsDto getQueueMetrics() {
        return monitoringService.getQueueMetrics();
    }

    @GetMapping("/workers")
    public List<MonitoringService.WorkerHeartbeatDto> getWorkers() {
        return monitoringService.getWorkers();
    }

    @GetMapping("/latency")
    public MonitoringService.LatencyMetricsDto getLatencyMetrics(
            @RequestParam(required = false) Instant since
    ) {
        return monitoringService.getLatencyMetrics(since);
    }

    @PostMapping("/retention/purge")
    public RawTranscriptRetentionService.PurgeResultDto purgeRawTranscripts(
            @RequestParam(required = false) Integer olderThanDays,
            @AuthenticationPrincipal AuthenticatedUser actor
    ) {
        return retentionService.purgeExpiredRawTranscripts(
                olderThanDays,
                actor.username(),
                actor.role().name(),
                true
        );
    }
}
