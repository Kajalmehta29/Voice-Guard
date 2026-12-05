package com.voiceguard.policy.registry;

public enum EvaluationMode {
    DETERMINISTIC,
    AI_CONTEXTUAL,
    HYBRID;

    public boolean includesDeterministic() {
        return this == DETERMINISTIC || this == HYBRID;
    }

    public boolean includesAi() {
        return this == AI_CONTEXTUAL || this == HYBRID;
    }
}
