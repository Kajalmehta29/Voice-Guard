package com.voiceguard.invariants;

import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.worker.DeadLetterStatus;
import com.voiceguard.worker.NonRetryableProcessingException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Invariant 7: Failed jobs remain visible in dead_letter_jobs / monitoring APIs
 * (with sanitized failure details) and are recoverable via ADMIN DLQ requeue.
 */
class FailureRecoveryDlqInvariantTest extends AbstractInvariantIntegrationTest {

    @Test
    void failedJobEntersDlqRemainsVisibleWithSanitizedReasonAndCompletesAfterRequeue() throws Exception {
        UUID callId = ingestCall("inv7-dlq-" + UUID.randomUUID(), "inv7-agent", List.of(
                Map.of("speaker", "AGENT", "text", "Hello, this call is recorded for quality and compliance.", "timestampMs", 0)
        ));

        // Inject fatal failure containing synthetic sensitive text to verify DLQ sanitization too
        doThrow(new NonRetryableProcessingException(
                "NON_RETRYABLE_ERROR",
                "Raw secret failure with phone +91 9876543210 and OTP 998877"
        )).when(llmEvaluator).evaluate(any());

        relayAndDrainAll();

        var deadCall = callRepository.findById(callId).orElseThrow();
        assertThat(deadCall.getStatus()).isEqualTo(CallStatus.DEAD_LETTERED);
        assertThat(deadCall.getComplianceOutcome()).isNotEqualTo(ComplianceOutcome.COMPLIANT);
        assertThat(deadCall.getLastErrorMessage()).doesNotContain("9876543210").doesNotContain("998877");

        var dlqJobs = deadLetterJobRepository.findByCallIdOrderByCreatedAtDesc(callId);
        assertThat(dlqJobs).hasSize(1);
        UUID dlqJobId = dlqJobs.getFirst().getId();
        assertThat(dlqJobs.getFirst().getStatus()).isEqualTo(DeadLetterStatus.OPEN);
        assertThat(dlqJobs.getFirst().getFailureReason()).doesNotContain("9876543210").doesNotContain("998877");

        String adminToken = loginAndGetToken("admin@voiceguard.test", "admin-test-password");

        // Visible in GET /api/v1/monitoring/dlq
        mockMvc.perform(get("/api/v1/monitoring/dlq?status=OPEN")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.id == '" + dlqJobId + "')]").exists());

        // Clear fault and requeue via ADMIN API
        reset(llmEvaluator);
        mockMvc.perform(post("/api/v1/monitoring/dlq/{dlqJobId}/requeue", dlqJobId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REQUEUED"));

        relayAndDrainAll();

        var recovered = callRepository.findById(callId).orElseThrow();
        assertThat(recovered.getStatus()).isEqualTo(CallStatus.COMPLETED);
        assertThat(recovered.getComplianceOutcome()).isEqualTo(ComplianceOutcome.COMPLIANT);
        assertThat(recovered.getProcessingGeneration()).isEqualTo(2);
    }
}
