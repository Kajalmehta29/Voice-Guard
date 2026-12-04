package com.voiceguard.security;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Environment-seeded dashboard user store for ADMIN, REVIEWER, and AUDITOR roles.
 * Intentionally omits self-registration, password reset, and user management flows.
 */
@Component
public class SeededUserStore {

    private record StoredAccount(String username, String passwordHash, UserRole role) {
    }

    private final Map<String, StoredAccount> accounts = new ConcurrentHashMap<>();
    private final PasswordEncoder passwordEncoder;
    private final String dummyHashForTimingEqualization;

    public SeededUserStore(VoiceGuardSecurityProperties properties, PasswordEncoder passwordEncoder) {
        this.passwordEncoder = passwordEncoder;
        this.dummyHashForTimingEqualization = passwordEncoder.encode("voiceguard-dummy-timing-guard");
        if (properties.getSeed().isEnabled()) {
            register(properties.getSeed().getAdmin(), UserRole.ADMIN);
            register(properties.getSeed().getReviewer(), UserRole.REVIEWER);
            register(properties.getSeed().getAuditor(), UserRole.AUDITOR);
        }
    }

    private void register(VoiceGuardSecurityProperties.AccountProperties account, UserRole role) {
        if (account == null || account.getUsername() == null || account.getUsername().isBlank()
                || account.getPassword() == null || account.getPassword().isBlank()) {
            return;
        }
        String normalized = account.getUsername().trim().toLowerCase(Locale.ROOT);
        accounts.put(normalized, new StoredAccount(normalized, passwordEncoder.encode(account.getPassword()), role));
    }

    public Optional<AuthenticatedUser> authenticate(String username, String rawPassword) {
        if (username == null || rawPassword == null) {
            return Optional.empty();
        }
        StoredAccount account = accounts.get(username.trim().toLowerCase(Locale.ROOT));
        if (account == null) {
            // Equalize BCrypt work factor so response timing does not reveal username existence
            passwordEncoder.matches(rawPassword, dummyHashForTimingEqualization);
            return Optional.empty();
        }
        if (!passwordEncoder.matches(rawPassword, account.passwordHash())) {
            return Optional.empty();
        }
        return Optional.of(new AuthenticatedUser(account.username(), account.role()));
    }
}
