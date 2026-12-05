package com.voiceguard.invariants;

import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.worker.CallStateMachine;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Invariant 10: Processing states strictly follow valid transitions at BOTH the Java
 * CallStateMachine layer and the PostgreSQL trg_audit_calls_status_transition trigger layer.
 */
class StateTransitionInvariantTest extends AbstractInvariantIntegrationTest {

    @Test
    void javaStateMachineAndDatabaseTriggerRejectIllegalStateJumps() throws Exception {
        // Verify full legal vs illegal transitions in CallStateMachine
        assertThat(CallStateMachine.isAllowed(CallStatus.INGESTED, CallStatus.QUEUED)).isTrue();
        assertThat(CallStateMachine.isAllowed(CallStatus.QUEUED, CallStatus.PROCESSING)).isTrue();
        assertThat(CallStateMachine.isAllowed(CallStatus.PROCESSING, CallStatus.COMPLETED)).isTrue();
        assertThat(CallStateMachine.isAllowed(CallStatus.PROCESSING, CallStatus.NEEDS_HUMAN_REVIEW)).isTrue();
        assertThat(CallStateMachine.isAllowed(CallStatus.PROCESSING, CallStatus.RETRY_SCHEDULED)).isTrue();
        assertThat(CallStateMachine.isAllowed(CallStatus.PROCESSING, CallStatus.DEAD_LETTERED)).isTrue();
        assertThat(CallStateMachine.isAllowed(CallStatus.RETRY_SCHEDULED, CallStatus.QUEUED)).isTrue();
        assertThat(CallStateMachine.isAllowed(CallStatus.DEAD_LETTERED, CallStatus.QUEUED)).isTrue();
        assertThat(CallStateMachine.isAllowed(CallStatus.COMPLETED, CallStatus.QUEUED)).isTrue();
        assertThat(CallStateMachine.isAllowed(CallStatus.NEEDS_HUMAN_REVIEW, CallStatus.QUEUED)).isTrue();

        assertThat(CallStateMachine.isAllowed(CallStatus.INGESTED, CallStatus.COMPLETED)).isFalse();
        assertThat(CallStateMachine.isAllowed(CallStatus.INGESTED, CallStatus.DEAD_LETTERED)).isFalse();
        assertThat(CallStateMachine.isAllowed(CallStatus.QUEUED, CallStatus.COMPLETED)).isFalse();
        assertThat(CallStateMachine.isAllowed(CallStatus.DEAD_LETTERED, CallStatus.COMPLETED)).isFalse();
        assertThat(CallStateMachine.isAllowed(CallStatus.COMPLETED, CallStatus.PROCESSING)).isFalse();

        // Verify DB trigger enforces illegal jump rejection directly on PostgreSQL
        UUID callId = ingestCall("inv10-state-" + UUID.randomUUID(), "inv10-agent", List.of(
                Map.of("speaker", "AGENT", "text", "Hello, this call is recorded.", "timestampMs", 0)
        ));

        // Illegal: INGESTED -> COMPLETED
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE audit_calls SET status = 'COMPLETED', compliance_outcome = 'COMPLIANT' WHERE id = ?", callId))
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining("Illegal audit_calls status transition");

        // Complete legally, then verify illegal jump COMPLETED -> PROCESSING is blocked by DB trigger
        relayAndDrainAll();
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE audit_calls SET status = 'PROCESSING', compliance_outcome = 'PENDING' WHERE id = ?", callId))
                .isInstanceOf(DataAccessException.class)
                .rootCause()
                .hasMessageContaining("Illegal audit_calls status transition");
    }
}
