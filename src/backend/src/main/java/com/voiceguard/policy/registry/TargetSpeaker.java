package com.voiceguard.policy.registry;

import com.voiceguard.ingestion.Speaker;

public enum TargetSpeaker {
    AGENT,
    CUSTOMER,
    ANY;

    public boolean matches(Speaker speaker) {
        if (speaker == null) {
            return false;
        }
        return switch (this) {
            case ANY -> true;
            case AGENT -> speaker == Speaker.AGENT;
            case CUSTOMER -> speaker == Speaker.CUSTOMER;
        };
    }
}
