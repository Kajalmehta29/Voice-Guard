package com.voiceguard.worker;

import com.voiceguard.ingestion.CallStatus;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Authoritative application-layer state machine for audit_calls.status.
 * Mirrors PostgreSQL's enforce_call_status_transition() trigger 1:1.
 */
public final class CallStateMachine {

    private static final Map<CallStatus, Set<CallStatus>> ALLOWED_TRANSITIONS = new EnumMap<>(CallStatus.class);

    static {
        ALLOWED_TRANSITIONS.put(CallStatus.INGESTED, EnumSet.of(CallStatus.QUEUED));
        ALLOWED_TRANSITIONS.put(CallStatus.QUEUED, EnumSet.of(CallStatus.PROCESSING));
        ALLOWED_TRANSITIONS.put(CallStatus.PROCESSING, EnumSet.of(
                CallStatus.COMPLETED,
                CallStatus.NEEDS_HUMAN_REVIEW,
                CallStatus.RETRY_SCHEDULED,
                CallStatus.DEAD_LETTERED
        ));
        ALLOWED_TRANSITIONS.put(CallStatus.RETRY_SCHEDULED, EnumSet.of(CallStatus.QUEUED));
        ALLOWED_TRANSITIONS.put(CallStatus.DEAD_LETTERED, EnumSet.of(CallStatus.QUEUED));
        ALLOWED_TRANSITIONS.put(CallStatus.COMPLETED, EnumSet.of(CallStatus.QUEUED));
        ALLOWED_TRANSITIONS.put(CallStatus.NEEDS_HUMAN_REVIEW, EnumSet.of(CallStatus.QUEUED));
    }

    private CallStateMachine() {
    }

    public static boolean isAllowed(CallStatus from, CallStatus to) {
        if (from == null || to == null) {
            return false;
        }
        if (from == to) {
            return true;
        }
        return ALLOWED_TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    public static void assertTransition(CallStatus from, CallStatus to) {
        if (!isAllowed(from, to)) {
            throw new IllegalStateTransitionException(from, to);
        }
    }

    public static class IllegalStateTransitionException extends IllegalStateException {
        private final CallStatus from;
        private final CallStatus to;

        public IllegalStateTransitionException(CallStatus from, CallStatus to) {
            super("Illegal call status transition from " + from + " to " + to);
            this.from = from;
            this.to = to;
        }

        public CallStatus getFrom() {
            return from;
        }

        public CallStatus getTo() {
            return to;
        }
    }
}
