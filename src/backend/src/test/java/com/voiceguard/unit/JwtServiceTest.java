package com.voiceguard.unit;

import com.voiceguard.security.AuthenticatedUser;
import com.voiceguard.security.JwtService;
import com.voiceguard.security.UserRole;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    private static final String SECRET = "unit-test-secret-with-at-least-thirty-two-bytes!";

    @Test
    void signsAndParsesValidToken() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        JwtService service = new JwtService(SECRET, 3600, fixedClock);

        String token = service.generateToken(new AuthenticatedUser("reviewer@voiceguard.test", UserRole.REVIEWER));
        var parsed = service.parseToken(token);

        assertThat(parsed).isPresent();
        assertThat(parsed.get().username()).isEqualTo("reviewer@voiceguard.test");
        assertThat(parsed.get().role()).isEqualTo(UserRole.REVIEWER);
    }

    @Test
    void rejectsExpiredAndTamperedTokens() {
        Clock issueClock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        JwtService issuer = new JwtService(SECRET, 60, issueClock);
        String token = issuer.generateToken(new AuthenticatedUser("admin@voiceguard.test", UserRole.ADMIN));

        JwtService expiredReader = new JwtService(
                SECRET, 60, Clock.fixed(Instant.parse("2026-01-01T00:05:00Z"), ZoneOffset.UTC)
        );
        assertThat(expiredReader.parseToken(token)).isEmpty();
        assertThat(issuer.parseToken(token + "tampered")).isEmpty();
    }

    @Test
    void rejectsWeakSecretShorterThan32Bytes() {
        assertThatThrownBy(() -> new JwtService("too-short", 3600, Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
