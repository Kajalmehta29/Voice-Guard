package com.voiceguard.invariants;

import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.policy.aggregator.AiExecutionStatus;
import com.voiceguard.policy.ai.LlmEvaluatorPort;
import com.voiceguard.policy.ai.LlmProviderException;
import com.voiceguard.policy.deterministic.DetectionSource;
import com.voiceguard.policy.registry.PolicySeverity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

/**
 * Invariant 3: Critical findings cannot be silently discarded under AI timeouts,
 * HTTP 5xx/rate-limit outages, or malformed AI outputs.
 */
class CriticalFindingPreservationInvariantTest extends AbstractInvariantIntegrationTest {

    @Test
    void criticalDeterministicFindingsSurviveAiTimeout5xxAndMalformedJson() throws Exception {
        // 1. AI Timeout
        UUID timeoutCallId = ingestCall("inv3-timeout-" + UUID.randomUUID(), "inv3-agent", List.of(
                Map.of("speaker", "AGENT", "text", "This call is recorded. Please share your OTP right now to disburse funds.", "timestampMs", 0)
        ));
        doThrow(new LlmProviderException("PROVIDER_TIMEOUT", true, true, "Upstream LLM timed out"))
                .when(llmEvaluator).evaluate(any());

        for (int i = 0; i < 3; i++) {
            outboxRelayService.relayPendingBatch();
            worker.pollAndProcessOnce();
            if (i < 2) {
                Thread.sleep(240);
            }
        }

        assertCriticalPreserved(timeoutCallId, AiExecutionStatus.TIMEOUT);

        // 2. Non-retryable Provider 5xx / Client Error
        UUID errorCallId = ingestCall("inv3-5xx-" + UUID.randomUUID(), "inv3-agent", List.of(
                Map.of("speaker", "AGENT", "text", "This call is recorded. Your loan approval is 100% guaranteed.", "timestampMs", 0)
        ));
        doThrow(new LlmProviderException("PROVIDER_CLIENT_ERROR", false, false, "Upstream 500 error"))
                .when(llmEvaluator).evaluate(any());

        relayAndDrainAll();
        assertCriticalPreserved(errorCallId, AiExecutionStatus.FAILED);

        // 3. Malformed AI JSON
        UUID malformedCallId = ingestCall("inv3-malformed-" + UUID.randomUUID(), "inv3-agent", List.of(
                Map.of("speaker", "AGENT", "text", "This call is recorded. We will send the police if you do not pay today.", "timestampMs", 0)
        ));
        doReturn(new LlmEvaluatorPort.LlmEvaluationResponse("mock-llm", "broken-v1", "not json at all", 9))
                .when(llmEvaluator).evaluate(any());

        relayAndDrainAll();
        assertCriticalPreserved(malformedCallId, AiExecutionStatus.MALFORMED_OUTPUT);
    }

    private void assertCriticalPreserved(UUID callId, AiExecutionStatus expectedAiStatus) {
        var call = callRepository.findById(callId).orElseThrow();
        assertThat(call.getStatus()).isEqualTo(CallStatus.NEEDS_HUMAN_REVIEW);
        assertThat(call.getComplianceOutcome()).isEqualTo(ComplianceOutcome.NON_COMPLIANT);

        var violations = violationRepository.findByCallIdOrderByCreatedAtAsc(callId);
        assertThat(violations).isNotEmpty();
        assertThat(violations).anyMatch(v ->
                v.getSeverity() == PolicySeverity.CRITICAL
                        && v.getDetectionSource() == DetectionSource.DETERMINISTIC
        );

        var executions = executionRepository.findByCallIdOrderByStartedAtDesc(callId);
        assertThat(executions).isNotEmpty();
        assertThat(executions.getFirst().getAiStatus()).isEqualTo(expectedAiStatus);
    }
}
