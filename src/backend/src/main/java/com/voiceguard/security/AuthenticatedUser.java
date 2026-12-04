package com.voiceguard.security;

public record AuthenticatedUser(String username, UserRole role) {
}
