package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.UserRole;

import java.util.UUID;

/** Authenticated caller derived from a verified JWT. */
public record AuthPrincipal(
        UUID id,
        UserRole role,
        UUID organizationId,
        String email,
        String phone
) {}
