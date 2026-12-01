package com.datapulse.ai.core.domain;

import java.time.Instant;
import java.util.UUID;

public record OrganizationAccount(
        UUID id,
        String name,
        String inviteCode,
        Instant createdAt
) {}
