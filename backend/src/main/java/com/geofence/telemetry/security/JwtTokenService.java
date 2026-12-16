package com.geofence.telemetry.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class JwtTokenService {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int MIN_SECRET_BYTES = 32;
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

    private final SecretKeySpec signingKey;
    private final long expiresInSec;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public JwtTokenService(SecurityProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, Clock.systemUTC());
    }

    public JwtTokenService(SecurityProperties properties, ObjectMapper objectMapper, Clock clock) {
        if (properties.jwtSecret() == null || properties.jwtSecret().isBlank()) {
            throw new IllegalStateException("JWT_SECRET (app.security.jwt-secret) must be set");
        }
        // The template value is public, so anyone could mint tokens against a stack left on it.
        if (properties.jwtSecret().contains("CHANGE_ME")) {
            throw new IllegalStateException(
                    "JWT_SECRET still holds the CHANGE_ME placeholder; set a random secret");
        }
        byte[] secretBytes = properties.jwtSecret().getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT_SECRET must be at least " + MIN_SECRET_BYTES + " bytes for HS256");
        }
        if (properties.jwtExpiresInSec() <= 0) {
            throw new IllegalStateException("JWT_EXPIRES_IN_SEC must be positive");
        }
        this.signingKey = new SecretKeySpec(secretBytes, HMAC_ALGORITHM);
        this.expiresInSec = properties.jwtExpiresInSec();
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public IssuedToken issueToken(AuthenticatedUser user) {
        Instant now = clock.instant();
        long iat = now.getEpochSecond();
        long exp = iat + expiresInSec;

        Map<String, Object> header = Map.of("alg", "HS256", "typ", "JWT");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sub", user.username());
        payload.put("role", user.role().name());
        payload.put("iat", iat);
        payload.put("exp", exp);

        try {
            String encodedHeader =
                    URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(header));
            String encodedPayload =
                    URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(payload));
            String signingInput = encodedHeader + "." + encodedPayload;
            byte[] signature = sign(signingInput.getBytes(StandardCharsets.US_ASCII));
            String token = signingInput + "." + URL_ENCODER.encodeToString(signature);
            return new IssuedToken(token, expiresInSec);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign JWT token", ex);
        }
    }

    public Optional<AuthenticatedUser> verifyToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty()) {
            return Optional.empty();
        }

        try {
            byte[] providedSig = URL_DECODER.decode(parts[2]);
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = sign(signingInput.getBytes(StandardCharsets.US_ASCII));
            if (!MessageDigest.isEqual(expectedSig, providedSig)) {
                return Optional.empty();
            }

            JsonNode headerNode = objectMapper.readTree(URL_DECODER.decode(parts[0]));
            if (!headerNode.isObject() || !"HS256".equals(headerNode.path("alg").asText())) {
                return Optional.empty();
            }

            JsonNode payloadNode = objectMapper.readTree(URL_DECODER.decode(parts[1]));
            if (!payloadNode.isObject()) {
                return Optional.empty();
            }

            JsonNode subNode = payloadNode.get("sub");
            JsonNode roleNode = payloadNode.get("role");
            JsonNode expNode = payloadNode.get("exp");
            if (subNode == null
                    || !subNode.isTextual()
                    || subNode.asText().isBlank()
                    || roleNode == null
                    || !roleNode.isTextual()
                    || expNode == null
                    || !expNode.isNumber()) {
                return Optional.empty();
            }

            long exp = expNode.asLong();
            long now = clock.instant().getEpochSecond();
            if (now >= exp) {
                return Optional.empty();
            }

            Role role = Role.valueOf(roleNode.asText());
            return Optional.of(new AuthenticatedUser(subNode.asText(), role));
        } catch (RuntimeException | java.io.IOException | GeneralSecurityException ex) {
            return Optional.empty();
        }
    }

    private byte[] sign(byte[] signingInput) throws GeneralSecurityException {
        Mac mac = Mac.getInstance(HMAC_ALGORITHM);
        mac.init(signingKey);
        return mac.doFinal(signingInput);
    }

    public record IssuedToken(String accessToken, long expiresInSec) {}
}
