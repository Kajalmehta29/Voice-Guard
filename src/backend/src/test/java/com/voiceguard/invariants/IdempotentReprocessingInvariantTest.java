package com.voiceguard.invariants;

import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Invariant 6: Reprocessing & duplicate Redis delivery cannot duplicate violation findings,
 * while audit_executions preserves every generation's reproducible snapshot.
 */
class IdempotentReprocessingInvariantTest extends AbstractInvariantIntegrationTest {

    @Test
    void threeManualReprocessesAndDuplicateStreamDeliveryProduceZeroDuplicateViolations() throws Exception {
        UUID callId = ingestCall("inv6-idempotent-" + UUID.randomUUID(), "inv6-agent", List.of(
                Map.of("speaker", "AGENT", "text", "Your loan is 100% guaranteed. Share your OTP and sign right now without reading the terms.", "timestampMs", 0)
        ));

        relayAndDrainAll();

        long baselineViolations = violationRepository.countByCallId(callId);
        assertThat(baselineViolations).isEqualTo(4); // guarantee, OTP, missing disclosure, contextual pressure

        // Inject duplicate Redis stream delivery for generation 1
        redisStreamGateway.publishAuditJob(UUID.randomUUID(), callId, 1, "CALL_INGESTED");
        redisStreamGateway.publishAuditJob(UUID.randomUUID(), callId, 1, "CALL_INGESTED");
        worker.pollAndProcessOnce();
        assertThat(violationRepository.countByCallId(callId)).isEqualTo(baselineViolations);

        // Trigger manual /reprocess 3 consecutive times (generations 2, 3, 4)
        String adminToken = loginAndGetToken("admin@voiceguard.test", "admin-test-password");
        for (int expectedGen = 2; expectedGen <= 4; expectedGen++) {
            mockMvc.perform(post("/api/v1/calls/{callId}/reprocess", callId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                    .andExpect(status().isAccepted());
            relayAndDrainAll();

            var call = callRepository.findById(callId).orElseThrow();
            assertThat(call.getStatus()).isEqualTo(CallStatus.COMPLETED);
            assertThat(call.getComplianceOutcome()).isEqualTo(ComplianceOutcome.NON_COMPLIANT);
            assertThat(call.getProcessingGeneration()).isEqualTo(expectedGen);
        }

        // Exactly 4 execution snapshots (gens 1..4), strictly zero duplicate violations
        assertThat(executionRepository.findByCallIdOrderByStartedAtDesc(callId)).hasSize(4);
        assertThat(violationRepository.countByCallId(callId)).isEqualTo(baselineViolations);
    }
}
