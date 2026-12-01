package com.datapulse.ai.api;

import com.datapulse.ai.api.service.AdminService;
import com.datapulse.ai.core.domain.AuthProvider;
import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.OrganizationAccount;
import com.datapulse.ai.core.domain.StorageObject;
import com.datapulse.ai.core.domain.StorageProvider;
import com.datapulse.ai.core.domain.UserAccount;
import com.datapulse.ai.core.domain.UserRole;
import com.datapulse.ai.core.domain.UserStatus;
import com.datapulse.ai.core.domain.VersionStatus;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.OrganizationRepositoryPort;
import com.datapulse.ai.core.ports.UserRepositoryPort;
import com.datapulse.ai.security.AuthPrincipal;
import com.datapulse.ai.shared.dto.AdminDtos.AdminDatasetResponse;
import com.datapulse.ai.shared.dto.AdminDtos.AdminOverviewResponse;
import com.datapulse.ai.shared.dto.AdminDtos.AdminUserResponse;
import com.datapulse.ai.shared.dto.AdminDtos.InviteCodeResponse;
import com.datapulse.ai.shared.exception.ForbiddenException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminServiceTest {

    private final UUID acmeOrg = UUID.randomUUID();
    private final UUID otherOrg = UUID.randomUUID();

    private final UUID adminId = UUID.randomUUID();
    private final UUID employeeId = UUID.randomUUID();
    private final UUID suspendedEmployeeId = UUID.randomUUID();
    private final UUID otherOrgAdminId = UUID.randomUUID();
    private final UUID individualId = UUID.randomUUID();

    private final OrganizationAccount acme = new OrganizationAccount(acmeOrg, "Acme Corp", "ORG-AAAAAA", Instant.now());
    private final OrganizationAccount other = new OrganizationAccount(otherOrg, "Globex", "ORG-BBBBBB", Instant.now());

    private final UserAccount admin = user(adminId, "Ada Admin", "ada@acme.com", UserRole.COMPANY_ADMIN, acmeOrg, UserStatus.ACTIVE, AuthProvider.EMAIL);
    private final UserAccount employee = user(employeeId, "Bob Employee", "bob@acme.com", UserRole.COMPANY_EMPLOYEE, acmeOrg, UserStatus.ACTIVE, AuthProvider.GOOGLE);
    private final UserAccount suspendedEmployee = user(suspendedEmployeeId, "Sue Suspended", "sue@acme.com", UserRole.COMPANY_EMPLOYEE, acmeOrg, UserStatus.SUSPENDED, AuthProvider.PHONE);
    private final UserAccount otherOrgAdmin = user(otherOrgAdminId, "Gina Globex", "gina@globex.com", UserRole.COMPANY_ADMIN, otherOrg, UserStatus.ACTIVE, AuthProvider.EMAIL);
    private final UserAccount individual = user(individualId, "Ivan Individual", "ivan@personal.com", UserRole.INDIVIDUAL, null, UserStatus.ACTIVE, AuthProvider.EMAIL);

    private final Dataset employeeDataset = dataset("acme-employee-data", employeeId, acmeOrg);
    private final Dataset adminDataset = dataset("acme-admin-data", adminId, acmeOrg);
    private final Dataset otherOrgDataset = dataset("globex-data", otherOrgAdminId, otherOrg);
    private final Dataset individualDataset = dataset("personal-data", individualId, null);

    private FakeUserRepository users;
    private FakeOrganizationRepository organizations;
    private AdminService adminService;

    @BeforeEach
    void setUp() {
        users = new FakeUserRepository(List.of(admin, employee, suspendedEmployee, otherOrgAdmin, individual));
        organizations = new FakeOrganizationRepository(List.of(acme, other));
        DatasetRepository datasets = new FakeDatasetRepository(
                List.of(employeeDataset, adminDataset, otherOrgDataset, individualDataset),
                List.of(
                        version(employeeDataset, VersionStatus.READY, 10L, 100L),
                        version(adminDataset, VersionStatus.PROCESSING, 5L, 50L),
                        version(otherOrgDataset, VersionStatus.READY, 999L, 999L),
                        version(individualDataset, VersionStatus.READY, 777L, 777L)));
        adminService = new AdminService(users, organizations, datasets);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Overview only aggregates the admin's own organization")
    void overviewIsTenantScoped() {
        authenticate(adminId, UserRole.COMPANY_ADMIN, acmeOrg);

        AdminOverviewResponse overview = adminService.getOverview();

        assertEquals(acmeOrg, overview.organizationId());
        assertEquals("Acme Corp", overview.organizationName());
        assertEquals("ORG-AAAAAA", overview.inviteCode());
        assertEquals(3, overview.totalMembers());
        assertEquals(2, overview.activeMembers());
        assertEquals(1, overview.suspendedMembers());
        assertEquals(2, overview.totalDatasets());
        assertEquals(15, overview.totalRowsProcessed());
        assertEquals(150, overview.totalStorageBytes());
    }

    @Test
    @DisplayName("User list only contains the admin's organization members")
    void usersAreTenantScoped() {
        authenticate(adminId, UserRole.COMPANY_ADMIN, acmeOrg);

        List<AdminUserResponse> members = adminService.getUsers();
        Map<UUID, AdminUserResponse> byId = members.stream()
                .collect(Collectors.toMap(AdminUserResponse::id, Function.identity()));

        assertEquals(3, members.size());
        assertFalse(byId.containsKey(otherOrgAdminId));
        assertFalse(byId.containsKey(individualId));
        assertEquals(1, byId.get(employeeId).datasetCount());
        assertEquals(0, byId.get(suspendedEmployeeId).datasetCount());
        assertEquals("GOOGLE", byId.get(employeeId).authProvider());
        assertEquals("SUSPENDED", byId.get(suspendedEmployeeId).status());
        assertEquals("COMPANY_EMPLOYEE", byId.get(employeeId).role());
    }

    @Test
    @DisplayName("Dataset list only contains the admin's organization datasets with owner details")
    void datasetsAreTenantScoped() {
        authenticate(adminId, UserRole.COMPANY_ADMIN, acmeOrg);

        List<AdminDatasetResponse> datasets = adminService.getDatasets();
        Map<UUID, AdminDatasetResponse> byId = datasets.stream()
                .collect(Collectors.toMap(AdminDatasetResponse::id, Function.identity()));

        assertEquals(2, datasets.size());
        assertFalse(byId.containsKey(otherOrgDataset.id()));
        assertFalse(byId.containsKey(individualDataset.id()));

        AdminDatasetResponse employeeRow = byId.get(employeeDataset.id());
        assertEquals(employeeId, employeeRow.ownerId());
        assertEquals("Bob Employee", employeeRow.ownerName());
        assertEquals("bob@acme.com", employeeRow.ownerEmail());
        assertEquals("READY", employeeRow.status());
        assertEquals(10L, employeeRow.rowCount());
    }

    @Test
    @DisplayName("Suspending a member of another company is forbidden")
    void crossOrganizationStatusUpdateRejected() {
        authenticate(adminId, UserRole.COMPANY_ADMIN, acmeOrg);

        assertThrows(ForbiddenException.class,
                () -> adminService.updateUserStatus(otherOrgAdminId, "SUSPENDED"));
        assertEquals(UserStatus.ACTIVE, users.findById(otherOrgAdminId).orElseThrow().status());

        assertThrows(ForbiddenException.class,
                () -> adminService.updateUserStatus(individualId, "SUSPENDED"));
        assertEquals(UserStatus.ACTIVE, users.findById(individualId).orElseThrow().status());
    }

    @Test
    @DisplayName("An admin cannot suspend their own account")
    void selfSuspendRejected() {
        authenticate(adminId, UserRole.COMPANY_ADMIN, acmeOrg);

        assertThrows(IllegalArgumentException.class,
                () -> adminService.updateUserStatus(adminId, "SUSPENDED"));
        assertEquals(UserStatus.ACTIVE, users.findById(adminId).orElseThrow().status());
    }

    @Test
    @DisplayName("Suspend and reactivate a member of the same organization")
    void suspendAndActivateMember() {
        authenticate(adminId, UserRole.COMPANY_ADMIN, acmeOrg);

        AdminUserResponse suspended = adminService.updateUserStatus(employeeId, "SUSPENDED");
        assertEquals("SUSPENDED", suspended.status());
        assertEquals(UserStatus.SUSPENDED, users.findById(employeeId).orElseThrow().status());

        AdminUserResponse reactivated = adminService.updateUserStatus(employeeId, "ACTIVE");
        assertEquals("ACTIVE", reactivated.status());
        assertEquals(UserStatus.ACTIVE, users.findById(employeeId).orElseThrow().status());
    }

    @Test
    @DisplayName("Invalid status values are rejected")
    void invalidStatusRejected() {
        authenticate(adminId, UserRole.COMPANY_ADMIN, acmeOrg);

        assertThrows(IllegalArgumentException.class,
                () -> adminService.updateUserStatus(employeeId, "DELETED"));
    }

    @Test
    @DisplayName("Invite code regeneration replaces and persists the code")
    void inviteCodeRegeneration() {
        authenticate(adminId, UserRole.COMPANY_ADMIN, acmeOrg);

        InviteCodeResponse response = adminService.regenerateInviteCode();

        assertTrue(response.inviteCode().matches("ORG-[A-Z0-9]{6}"));
        assertNotEquals("ORG-AAAAAA", response.inviteCode());
        assertEquals(response.inviteCode(), organizations.findById(acmeOrg).orElseThrow().inviteCode());
        assertTrue(organizations.findByInviteCode(response.inviteCode()).isPresent());
    }

    @Test
    @DisplayName("Individuals and company employees are forbidden from every admin operation")
    void nonAdminsAreForbidden() {
        for (AuthPrincipal caller : List.of(
                new AuthPrincipal(individualId, UserRole.INDIVIDUAL, null, individual.email(), null),
                new AuthPrincipal(employeeId, UserRole.COMPANY_EMPLOYEE, acmeOrg, employee.email(), null))) {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(caller, null, List.of()));

            assertThrows(ForbiddenException.class, adminService::getOverview);
            assertThrows(ForbiddenException.class, adminService::getUsers);
            assertThrows(ForbiddenException.class, adminService::getDatasets);
            assertThrows(ForbiddenException.class, adminService::regenerateInviteCode);
            assertThrows(ForbiddenException.class, () -> adminService.updateUserStatus(employeeId, "ACTIVE"));
        }
    }

    @Test
    @DisplayName("An admin without an organization cannot use the console")
    void adminWithoutOrganizationForbidden() {
        authenticate(adminId, UserRole.COMPANY_ADMIN, null);

        assertThrows(ForbiddenException.class, adminService::getOverview);
    }

    private void authenticate(UUID id, UserRole role, UUID organizationId) {
        AuthPrincipal principal = new AuthPrincipal(id, role, organizationId, null, null);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private static UserAccount user(UUID id, String name, String email, UserRole role, UUID organizationId,
                                    UserStatus status, AuthProvider provider) {
        return new UserAccount(id, name, email, null, null, provider, role, organizationId, status, Instant.now());
    }

    private static Dataset dataset(String name, UUID ownerId, UUID organizationId) {
        Instant now = Instant.now();
        return new Dataset(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), name, null, now, now,
                ownerId, organizationId);
    }

    private static DatasetVersion version(Dataset dataset, VersionStatus status, long rows, long bytes) {
        Instant now = Instant.now();
        StorageObject storage = new StorageObject("bucket", "key", "uri", "etag", bytes, "text/csv", "checksum",
                StorageProvider.MINIO);
        return new DatasetVersion(UUID.randomUUID(), dataset.id(), "v1", null, "file.csv", storage, rows, status,
                "test", now, now);
    }

    private static final class FakeUserRepository implements UserRepositoryPort {
        private final Map<UUID, UserAccount> usersById;

        private FakeUserRepository(List<UserAccount> seed) {
            this.usersById = seed.stream().collect(Collectors.toMap(UserAccount::id, Function.identity()));
        }

        @Override
        public UserAccount save(UserAccount user) {
            usersById.put(user.id(), user);
            return user;
        }

        @Override
        public Optional<UserAccount> findById(UUID id) {
            return Optional.ofNullable(usersById.get(id));
        }

        @Override
        public Optional<UserAccount> findByEmail(String email) {
            return usersById.values().stream().filter(u -> Objects.equals(u.email(), email)).findFirst();
        }

        @Override
        public Optional<UserAccount> findByPhone(String phone) {
            return usersById.values().stream().filter(u -> Objects.equals(u.phone(), phone)).findFirst();
        }

        @Override
        public List<UserAccount> findByOrganizationId(UUID organizationId) {
            return usersById.values().stream()
                    .filter(u -> Objects.equals(u.organizationId(), organizationId))
                    .toList();
        }
    }

    private static final class FakeOrganizationRepository implements OrganizationRepositoryPort {
        private final Map<UUID, OrganizationAccount> organizationsById;

        private FakeOrganizationRepository(List<OrganizationAccount> seed) {
            this.organizationsById = seed.stream().collect(Collectors.toMap(OrganizationAccount::id, Function.identity()));
        }

        @Override
        public OrganizationAccount save(OrganizationAccount organization) {
            organizationsById.put(organization.id(), organization);
            return organization;
        }

        @Override
        public Optional<OrganizationAccount> findById(UUID id) {
            return Optional.ofNullable(organizationsById.get(id));
        }

        @Override
        public Optional<OrganizationAccount> findByInviteCode(String inviteCode) {
            return organizationsById.values().stream()
                    .filter(o -> Objects.equals(o.inviteCode(), inviteCode))
                    .findFirst();
        }
    }

    private static final class FakeDatasetRepository implements DatasetRepository {
        private final List<Dataset> datasets;
        private final List<DatasetVersion> versions;

        private FakeDatasetRepository(List<Dataset> datasets, List<DatasetVersion> versions) {
            this.datasets = datasets;
            this.versions = versions;
        }

        @Override
        public Dataset save(Dataset dataset) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Dataset> findById(UUID id) {
            return datasets.stream().filter(dataset -> dataset.id().equals(id)).findFirst();
        }

        @Override
        public List<Dataset> findByWorkspaceId(UUID workspaceId) {
            return List.of();
        }

        @Override
        public DatasetVersion saveVersion(DatasetVersion version) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<DatasetVersion> findVersionById(UUID versionId) {
            return versions.stream().filter(version -> version.id().equals(versionId)).findFirst();
        }

        @Override
        public List<DatasetVersion> findVersionsByDatasetId(UUID datasetId) {
            return versions.stream().filter(version -> version.datasetId().equals(datasetId)).toList();
        }

        @Override
        public long countVersionsByStatus(VersionStatus status) {
            return versions.stream().filter(version -> version.status() == status).count();
        }

        @Override
        public List<DatasetVersion> findAllVersions() {
            return versions;
        }

        @Override
        public long getTotalStorageBytes() {
            return versions.stream()
                    .mapToLong(version -> version.storageObject() != null ? version.storageObject().size() : 0L)
                    .sum();
        }

        @Override
        public List<Dataset> findAll() {
            return datasets;
        }

        @Override
        public void deleteById(UUID id) {
            throw new UnsupportedOperationException();
        }
    }
}
