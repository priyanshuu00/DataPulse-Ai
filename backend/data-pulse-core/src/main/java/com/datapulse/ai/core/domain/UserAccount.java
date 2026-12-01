package com.datapulse.ai.core.domain;

import java.time.Instant;
import java.util.UUID;

public record UserAccount(
        UUID id,
        String name,
        String email,
        String phone,
        String passwordHash,
        AuthProvider authProvider,
        UserRole role,
        UUID organizationId,
        UserStatus status,
        Instant createdAt
) {}
