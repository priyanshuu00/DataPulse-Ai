package com.datapulse.ai.core.domain;

import java.time.Instant;
import java.util.UUID;

public record Dataset(
    UUID id,
    UUID workspaceId,
    UUID dataSourceId,
    String name,
    String description,
    Instant createdAt,
    Instant updatedAt,
    UUID ownerId,
    UUID organizationId
) {
    /** Legacy constructor for datasets created before multi-tenancy was introduced. */
    public Dataset(UUID id, UUID workspaceId, UUID dataSourceId, String name, String description,
                   Instant createdAt, Instant updatedAt) {
        this(id, workspaceId, dataSourceId, name, description, createdAt, updatedAt, null, null);
    }
}
