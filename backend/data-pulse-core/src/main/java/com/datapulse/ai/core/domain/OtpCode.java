package com.datapulse.ai.core.domain;

import java.time.Instant;
import java.util.UUID;

public record OtpCode(
        UUID id,
        String phone,
        String codeHash,
        Instant expiresAt,
        boolean used,
        Instant createdAt
) {}
