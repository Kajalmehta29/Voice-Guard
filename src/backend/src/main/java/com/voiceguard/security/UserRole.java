package com.voiceguard.security;

public enum UserRole {
    ADMIN,
    REVIEWER,
    AUDITOR,
    INGESTION_CLIENT;

    public String asAuthority() {
        return "ROLE_" + name();
    }
}
