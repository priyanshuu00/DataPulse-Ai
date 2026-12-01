package com.datapulse.ai.shared.dto;

import jakarta.validation.constraints.NotBlank;

import java.time.Instant;
import java.util.UUID;

/** Request/response payloads for the company admin console. */
public final class AdminDtos {

    private AdminDtos() {}

    public record AdminOverviewResponse(
            UUID organizationId,
            String organizationName,
            String inviteCode,
            long totalMembers,
            long activeMembers,
            long suspendedMembers,
            long totalDatasets,
            long totalRowsProcessed,
            long totalStorageBytes
    ) {}

    public record AdminUserResponse(
            UUID id,
            String name,
            String email,
            String phone,
            String authProvider,
            String role,
            String status,
            long datasetCount,
            Instant createdAt
    ) {}

    public record UpdateUserStatusRequest(
            @NotBlank(message = "Status is required") String status
    ) {}

    public record AdminDatasetResponse(
            UUID id,
            String name,
            UUID ownerId,
            String ownerName,
            String ownerEmail,
            String ownerPhone,
            String status,
            Long rowCount,
            Instant createdAt
    ) {}

    public record InviteCodeResponse(String inviteCode) {}
}
