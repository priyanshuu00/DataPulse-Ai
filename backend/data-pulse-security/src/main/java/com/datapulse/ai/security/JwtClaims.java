package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.UserRole;

import java.util.UUID;

public record JwtClaims(
        UUID userId,
        UserRole role,
        UUID organizationId,
        String email,
        String phone
) {}
