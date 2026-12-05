package com.voiceguard.invariants;

import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.outbox.OutboxStatus;
import com.voiceguard.worker.StreamJobMessage;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/**
 * Invariant 2: Accepted calls cannot silently disappear — durable transactional outbox survives
 * Redis outage, and XAUTOCLAIM crash recovery reclaims pending jobs after mid-processing worker crash.
 */
class OutboxDurabilityInvariantTest extends AbstractInvariantIntegrationTest {

    @Test
    void acceptedCallSurvivesRedisOutageAndCompletesOnceRedisRecovers() throws Exception {
        doThrow(new RedisConnectionFailureException("Simulated Redis outage"))
                .when(redisStreamGateway).publishAuditJob(any(), any(), anyInt(), anyString());

        UUID callId = ingestCall("inv2-redis-outage-" + UUID.randomUUID(), "inv2-agent", List.of(
                Map.of("speaker", "AGENT", "text", "Hello, this call is recorded for quality and compliance.", "timestampMs", 0)
        ));

        // Relay attempt during outage must NOT lose the outbox event
        int publishedDuringOutage = outboxRelayService.relayPendingBatch();
        assertThat(publishedDuringOutage).isEqualTo(0);

        var outboxEvents = outboxEventRepository.findByAggregateTypeAndAggregateIdOrderByCreatedAtAsc("AUDIT_CALL", callId);
        assertThat(outboxEvents).hasSize(1);
        assertThat(outboxEvents.getFirst().getStatus()).isEqualTo(OutboxStatus.PENDING);

        // Recover Redis and expire backoff timestamp to simulate next scheduled poll
        reset(redisStreamGateway);
        jdbcTemplate.update("UPDATE outbox_events SET next_attempt_at = NOW() - INTERVAL '1 second' WHERE aggregate_id = ?", callId);

        relayAndDrainAll();

        var call = callRepository.findById(callId).orElseThrow();
        assertThat(call.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(call.getComplianceOutcome()).isEqualTo(ComplianceOutcome.COMPLIANT);
    }

    @Test
    void workerCrashMidProcessingIsReclaimedByXautoclaimAndCompletesCleanly() throws Exception {
        UUID callId = ingestCall("inv2-crash-reclaim-" + UUID.randomUUID(), "inv2-agent", List.of(
                Map.of("speaker", "AGENT", "text", "Hello, I am an AI voice assistant and this call is recorded.", "timestampMs", 0)
        ));

        outboxRelayService.relayPendingBatch();

        // Simulate crashed worker reading from consumer group without XACKing or committing
        List<StreamJobMessage> stolen = redisStreamGateway.readGroup("crashed-worker-inv2", 10);
        assertThat(stolen).anyMatch(m -> m.callId().equals(callId));

        Thread.sleep(220);

        worker.resetAutoClaimCursor();
        int reclaimed = worker.reclaimAndProcessStalePending("healthy-recovery-worker", Duration.ofMillis(100), 10);
        assertThat(reclaimed).isGreaterThanOrEqualTo(1);

        var call = callRepository.findById(callId).orElseThrow();
        assertThat(call.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(call.getComplianceOutcome()).isEqualTo(ComplianceOutcome.COMPLIANT);
    }
}
