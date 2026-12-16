package com.geofence.telemetry.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class JwtTokenServiceTest {

    private static final String VALID_SECRET = "0123456789abcdef0123456789abcdef";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void rejectsWeakSecret() {
        SecurityProperties props = new SecurityProperties("too-short", 3600, "unused");
        assertThatThrownBy(() -> new JwtTokenService(props, objectMapper))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
    }

    @Test
    void rejectsTemplatePlaceholderSecret() {
        SecurityProperties props =
                new SecurityProperties(
                        "CHANGE_ME_REPLACE_WITH_AT_LEAST_32_BYTE_RANDOM_SECRET", 3600, "unused");
        assertThatThrownBy(() -> new JwtTokenService(props, objectMapper))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CHANGE_ME");
    }

    @Test
    void issuesAndVerifiesHs256Token() {
        Instant now = Instant.parse("2026-11-02T06:00:00Z");
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);
        SecurityProperties props = new SecurityProperties(VALID_SECRET, 3600, "unused");
        JwtTokenService service = new JwtTokenService(props, objectMapper, fixedClock);

        JwtTokenService.IssuedToken issued =
                service.issueToken(new AuthenticatedUser("op01", Role.OPERATOR));

        assertThat(issued.expiresInSec()).isEqualTo(3600);
        Optional<AuthenticatedUser> verified = service.verifyToken(issued.accessToken());
        assertThat(verified).contains(new AuthenticatedUser("op01", Role.OPERATOR));
    }

    @Test
    void rejectsExpiredAndTamperedTokens() {
        Instant issuedAt = Instant.parse("2026-11-02T06:00:00Z");
        SecurityProperties props = new SecurityProperties(VALID_SECRET, 60, "unused");
        JwtTokenService issuer =
                new JwtTokenService(props, objectMapper, Clock.fixed(issuedAt, ZoneOffset.UTC));

        String token = issuer.issueToken(new AuthenticatedUser("feed", Role.INGEST)).accessToken();

        // Tamper signature
        String tampered = token.substring(0, token.length() - 2) + "aa";
        assertThat(issuer.verifyToken(tampered)).isEmpty();

        // Expired token
        JwtTokenService verifierLater =
                new JwtTokenService(
                        props, objectMapper, Clock.fixed(issuedAt.plusSeconds(61), ZoneOffset.UTC));
        assertThat(verifierLater.verifyToken(token)).isEmpty();
    }
}
