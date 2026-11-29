package com.datapulse.ai.shared.event;

import java.util.UUID;

public record DatasetValidationCompletedPayload(
    UUID datasetId,
    UUID versionId,
    UUID workspaceId,
    boolean passed,
    long rowCount,
    String status
) {}

