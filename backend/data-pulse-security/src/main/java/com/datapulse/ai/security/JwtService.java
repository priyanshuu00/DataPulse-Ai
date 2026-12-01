package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.UserRole;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/** Minimal HMAC-SHA256 JWT implementation (no external JWT dependency). */
public class JwtService {

    public static final String DEV_SECRET = "datapulse-dev-secret-change-me-0123456789abcdef";
    private static final Logger log = LoggerFactory.getLogger(JwtService.class);
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final byte[] secret;
    private final long ttlSeconds;
    private final ObjectMapper mapper = new ObjectMapper();

    public JwtService(String secret, long ttlSeconds) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 characters long");
        }
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.ttlSeconds = ttlSeconds;
        if (DEV_SECRET.equals(secret)) {
            log.warn("JWT_SECRET is using the built-in development default. Set JWT_SECRET before deploying.");
        }
    }

    public String generate(UUID userId, UserRole role, UUID organizationId, String email, String phone) {
        long now = Instant.now().getEpochSecond();
        ObjectNode header = mapper.createObjectNode().put("alg", "HS256").put("typ", "JWT");
        ObjectNode payload = mapper.createObjectNode()
                .put("sub", userId.toString())
                .put("role", role.name())
                .put("iat", now)
                .put("exp", now + ttlSeconds);
        if (organizationId != null) {
            payload.put("orgId", organizationId.toString());
        }
        if (email != null) {
            payload.put("email", email);
        }
        if (phone != null) {
            payload.put("phone", phone);
        }

        String signingInput = encode(header.toString().getBytes(StandardCharsets.UTF_8))
                + "." + encode(payload.toString().getBytes(StandardCharsets.UTF_8));
        return signingInput + "." + encode(sign(signingInput));
    }

    public Optional<JwtClaims> verify(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length != 3) {
                return Optional.empty();
            }
            String signingInput = parts[0] + "." + parts[1];
            if (!MessageDigest.isEqual(sign(signingInput), DECODER.decode(parts[2]))) {
                return Optional.empty();
            }

            JsonNode payload = mapper.readTree(DECODER.decode(parts[1]));
            if (payload.path("exp").asLong(0) < Instant.now().getEpochSecond()) {
                return Optional.empty();
            }

            return Optional.of(new JwtClaims(
                    UUID.fromString(payload.get("sub").asText()),
                    UserRole.valueOf(payload.get("role").asText()),
                    payload.hasNonNull("orgId") ? UUID.fromString(payload.get("orgId").asText()) : null,
                    payload.hasNonNull("email") ? payload.get("email").asText() : null,
                    payload.hasNonNull("phone") ? payload.get("phone").asText() : null
            ));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private byte[] sign(String signingInput) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(signingInput.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("Unable to sign JWT", ex);
        }
    }

    private static String encode(byte[] bytes) {
        return ENCODER.encodeToString(bytes);
    }
}
