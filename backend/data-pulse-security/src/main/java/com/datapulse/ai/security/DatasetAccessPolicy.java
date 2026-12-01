package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.UserRole;

import java.util.UUID;

/** Single place for the dataset isolation matrix. */
public final class DatasetAccessPolicy {

    private DatasetAccessPolicy() {}

    public static boolean canRead(AuthPrincipal user, UUID ownerId, UUID organizationId) {
        if (user == null) {
            return false;
        }
        if (user.id().equals(ownerId)) {
            return true;
        }
        return user.role() == UserRole.COMPANY_ADMIN
                && user.organizationId() != null
                && user.organizationId().equals(organizationId);
    }

    public static boolean canDelete(AuthPrincipal user, UUID ownerId) {
        return user != null && user.id().equals(ownerId);
    }
}
