package com.voiceguard.policy.registry;

public enum PolicySeverity {
    LOW(1),
    MEDIUM(2),
    HIGH(3),
    CRITICAL(4);

    private final int rank;

    PolicySeverity(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    public boolean isAtLeast(PolicySeverity minimum) {
        return this.rank >= minimum.rank;
    }
}
