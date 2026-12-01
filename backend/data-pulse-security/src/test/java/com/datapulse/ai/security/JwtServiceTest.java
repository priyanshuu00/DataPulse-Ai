package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.UserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtServiceTest {

    private static final String SECRET = "unit-test-secret-0123456789-0123456789";

    @Test
    @DisplayName("Generated token round-trips the user claims")
    void roundTrip() {
        JwtService jwt = new JwtService(SECRET, 3600);
        UUID userId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();

        String token = jwt.generate(userId, UserRole.COMPANY_ADMIN, orgId, "admin@acme.com", null);
        JwtClaims claims = jwt.verify(token).orElseThrow();

        assertEquals(userId, claims.userId());
        assertEquals(UserRole.COMPANY_ADMIN, claims.role());
        assertEquals(orgId, claims.organizationId());
        assertEquals("admin@acme.com", claims.email());
    }

    @Test
    @DisplayName("Tampered payload is rejected")
    void tamperedTokenRejected() {
        JwtService jwt = new JwtService(SECRET, 3600);
        String token = jwt.generate(UUID.randomUUID(), UserRole.INDIVIDUAL, null, "a@b.com", null);
        String[] parts = token.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "x." + parts[2];

        assertTrue(jwt.verify(tampered).isEmpty());
    }

    @Test
    @DisplayName("Token signed with a different secret is rejected")
    void foreignSignatureRejected() {
        JwtService issuer = new JwtService(SECRET, 3600);
        JwtService verifier = new JwtService("another-secret-0123456789-0123456789", 3600);

        String token = issuer.generate(UUID.randomUUID(), UserRole.INDIVIDUAL, null, null, "+15550001");

        assertTrue(verifier.verify(token).isEmpty());
    }

    @Test
    @DisplayName("Expired token is rejected")
    void expiredTokenRejected() {
        JwtService jwt = new JwtService(SECRET, -1);

        String token = jwt.generate(UUID.randomUUID(), UserRole.INDIVIDUAL, null, null, null);

        assertEquals(Optional.empty(), jwt.verify(token));
    }

    @Test
    @DisplayName("Malformed tokens never throw")
    void malformedTokenRejected() {
        JwtService jwt = new JwtService(SECRET, 3600);

        assertFalse(jwt.verify("not-a-jwt").isPresent());
        assertFalse(jwt.verify("").isPresent());
        assertFalse(jwt.verify("a.b.c").isPresent());
    }

    @Test
    @DisplayName("Short secrets are rejected at construction")
    void shortSecretRejected() {
        assertThrows(IllegalStateException.class, () -> new JwtService("too-short", 3600));
    }
}
