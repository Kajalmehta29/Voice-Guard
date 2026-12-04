package com.voiceguard.unit;

import com.voiceguard.ingestion.AuditCallEntity;
import com.voiceguard.ingestion.CallStatus;
import com.voiceguard.ingestion.ComplianceOutcome;
import com.voiceguard.worker.CallStateMachine;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CallStateMachineTest {

    @Test
    void enforcesExactAllowedAndDisallowedTransitionMatrixAcrossAll49Pairs() {
        Map<CallStatus, Set<CallStatus>> expected = Map.of(
                CallStatus.INGESTED, Set.of(CallStatus.INGESTED, CallStatus.QUEUED),
                CallStatus.QUEUED, Set.of(CallStatus.QUEUED, CallStatus.PROCESSING),
                CallStatus.PROCESSING, Set.of(
                        CallStatus.PROCESSING,
                        CallStatus.COMPLETED,
                        CallStatus.NEEDS_HUMAN_REVIEW,
                        CallStatus.RETRY_SCHEDULED,
                        CallStatus.DEAD_LETTERED
                ),
                CallStatus.RETRY_SCHEDULED, Set.of(CallStatus.RETRY_SCHEDULED, CallStatus.QUEUED),
                CallStatus.DEAD_LETTERED, Set.of(CallStatus.DEAD_LETTERED, CallStatus.QUEUED),
                CallStatus.COMPLETED, Set.of(CallStatus.COMPLETED, CallStatus.QUEUED),
                CallStatus.NEEDS_HUMAN_REVIEW, Set.of(CallStatus.NEEDS_HUMAN_REVIEW, CallStatus.QUEUED)
        );

        for (CallStatus from : CallStatus.values()) {
            for (CallStatus to : CallStatus.values()) {
                boolean allowed = expected.get(from).contains(to);
                assertThat(CallStateMachine.isAllowed(from, to))
                        .as("Transition %s -> %s", from, to)
                        .isEqualTo(allowed);

                if (allowed) {
                    CallStateMachine.assertTransition(from, to);
                } else {
                    assertThatThrownBy(() -> CallStateMachine.assertTransition(from, to))
                            .isInstanceOf(CallStateMachine.IllegalStateTransitionException.class);
                }
            }
        }
    }

    @Test
    void entityGuardsPreventInvalidComplianceOutcomesOnTransitions() {
        AuditCallEntity call = new AuditCallEntity(
                UUID.randomUUID(), UUID.randomUUID(), "t1", "s1", "k1", "c1",
                UUID.randomUUID(), "VOICE", CallStatus.INGESTED, ComplianceOutcome.PENDING,
                "a".repeat(64), Map.of(), null, null, Instant.now()
        );

        // Illegal jump directly from INGESTED -> PROCESSING
        assertThatThrownBy(() -> call.markProcessing(Instant.now()))
                .isInstanceOf(CallStateMachine.IllegalStateTransitionException.class);

        call.markQueued();
        call.markProcessing(Instant.now());

        // COMPLETED cannot carry PENDING or INDETERMINATE
        assertThatThrownBy(() -> call.markCompleted(ComplianceOutcome.PENDING, Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);

        // NEEDS_HUMAN_REVIEW cannot carry COMPLIANT
        assertThatThrownBy(() -> call.markNeedsHumanReview(ComplianceOutcome.COMPLIANT, "E", "msg", Instant.now()))
                .isInstanceOf(IllegalArgumentException.class);

        call.markCompleted(ComplianceOutcome.COMPLIANT, Instant.now());
        call.requeueForNextGeneration();
        assertThat(call.getStatus()).isEqualTo(CallStatus.QUEUED);
        assertThat(call.getComplianceOutcome()).isEqualTo(ComplianceOutcome.PENDING);
        assertThat(call.getProcessingGeneration()).isEqualTo(2);
    }
}
