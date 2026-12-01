package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.UserRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatasetAccessPolicyTest {

    private final UUID individualId = UUID.randomUUID();
    private final UUID employeeId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();
    private final UUID otherUserId = UUID.randomUUID();
    private final UUID acmeOrg = UUID.randomUUID();
    private final UUID otherOrg = UUID.randomUUID();

    private final AuthPrincipal individual = new AuthPrincipal(individualId, UserRole.INDIVIDUAL, null, null, null);
    private final AuthPrincipal employee = new AuthPrincipal(employeeId, UserRole.COMPANY_EMPLOYEE, acmeOrg, null, null);
    private final AuthPrincipal admin = new AuthPrincipal(adminId, UserRole.COMPANY_ADMIN, acmeOrg, null, null);

    @Test
    @DisplayName("Owners can read and delete their own dataset in every role")
    void ownersHaveFullAccess() {
        assertTrue(DatasetAccessPolicy.canRead(individual, individualId, null));
        assertTrue(DatasetAccessPolicy.canDelete(individual, individualId));
        assertTrue(DatasetAccessPolicy.canRead(employee, employeeId, acmeOrg));
        assertTrue(DatasetAccessPolicy.canDelete(employee, employeeId));
        assertTrue(DatasetAccessPolicy.canRead(admin, adminId, acmeOrg));
        assertTrue(DatasetAccessPolicy.canDelete(admin, adminId));
    }

    @Test
    @DisplayName("Individual and employee users cannot read someone else's dataset")
    void nonAdminsAreIsolatedToTheirOwnData() {
        assertFalse(DatasetAccessPolicy.canRead(individual, otherUserId, null));
        assertFalse(DatasetAccessPolicy.canRead(employee, otherUserId, acmeOrg));
        assertFalse(DatasetAccessPolicy.canDelete(employee, otherUserId));
    }

    @Test
    @DisplayName("Company admin can read datasets inside their own company")
    void adminReadsOwnCompany() {
        assertTrue(DatasetAccessPolicy.canRead(admin, otherUserId, acmeOrg));
    }

    @Test
    @DisplayName("Company admin cannot read another company's or an individual's dataset")
    void adminCannotCrossTenantBoundaries() {
        assertFalse(DatasetAccessPolicy.canRead(admin, otherUserId, otherOrg));
        assertFalse(DatasetAccessPolicy.canRead(admin, otherUserId, null));
    }

    @Test
    @DisplayName("Company admin can only delete datasets they own")
    void adminDeletesOnlyOwnDatasets() {
        assertFalse(DatasetAccessPolicy.canDelete(admin, otherUserId));
        assertTrue(DatasetAccessPolicy.canDelete(admin, adminId));
    }

    @Test
    @DisplayName("No principal means no access")
    void anonymousHasNoAccess() {
        assertFalse(DatasetAccessPolicy.canRead(null, individualId, null));
        assertFalse(DatasetAccessPolicy.canDelete(null, individualId));
    }
}
