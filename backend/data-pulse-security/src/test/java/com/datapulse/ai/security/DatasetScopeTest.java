package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.UserRole;
import com.datapulse.ai.core.domain.VersionStatus;
import com.datapulse.ai.core.ports.DatasetRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatasetScopeTest {

    private final UUID individualId = UUID.randomUUID();
    private final UUID otherIndividualId = UUID.randomUUID();
    private final UUID employeeId = UUID.randomUUID();
    private final UUID colleagueId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();
    private final UUID acmeOrg = UUID.randomUUID();
    private final UUID otherOrg = UUID.randomUUID();

    private final Dataset individualDataset = dataset(individualId, null, "individual");
    private final Dataset otherIndividualDataset = dataset(otherIndividualId, null, "other-individual");
    private final Dataset employeeDataset = dataset(employeeId, acmeOrg, "employee");
    private final Dataset colleagueDataset = dataset(colleagueId, acmeOrg, "colleague");
    private final Dataset adminDataset = dataset(adminId, acmeOrg, "admin");
    private final Dataset otherOrgDataset = dataset(otherIndividualId, otherOrg, "other-org");

    private final DatasetRepository repository = new InMemoryDatasetRepository(
            List.of(individualDataset, otherIndividualDataset, employeeDataset,
                    colleagueDataset, adminDataset, otherOrgDataset),
            List.of(
                    version(individualDataset),
                    version(otherIndividualDataset),
                    version(employeeDataset),
                    version(colleagueDataset),
                    version(adminDataset),
                    version(otherOrgDataset)));

    @Test
    @DisplayName("Individuals see only datasets they own")
    void individualsSeeOwnDatasetsOnly() {
        AuthPrincipal individual = new AuthPrincipal(individualId, UserRole.INDIVIDUAL, null, null, null);

        assertEquals(List.of(individualDataset), DatasetScope.visibleDatasets(repository, individual));
        assertEquals(List.of(individualDataset.id()),
                DatasetScope.visibleVersions(repository, individual).stream().map(DatasetVersion::datasetId).toList());
    }

    @Test
    @DisplayName("Company employees see only datasets they own, not colleagues' data")
    void employeesSeeOwnDatasetsOnly() {
        AuthPrincipal employee = new AuthPrincipal(employeeId, UserRole.COMPANY_EMPLOYEE, acmeOrg, null, null);

        assertEquals(List.of(employeeDataset), DatasetScope.visibleDatasets(repository, employee));
        assertFalse(DatasetScope.canReadVersion(repository, employee, versionIdOf(colleagueDataset)));
        assertTrue(DatasetScope.canReadVersion(repository, employee, versionIdOf(employeeDataset)));
    }

    @Test
    @DisplayName("Company admins see every dataset in their own organization only")
    void adminsSeeOwnOrganizationOnly() {
        AuthPrincipal admin = new AuthPrincipal(adminId, UserRole.COMPANY_ADMIN, acmeOrg, null, null);

        assertEquals(List.of(employeeDataset, colleagueDataset, adminDataset),
                DatasetScope.visibleDatasets(repository, admin));
        assertTrue(DatasetScope.canReadVersion(repository, admin, versionIdOf(colleagueDataset)));
        assertFalse(DatasetScope.canReadVersion(repository, admin, versionIdOf(individualDataset)));
        assertFalse(DatasetScope.canReadVersion(repository, admin, versionIdOf(otherOrgDataset)));
    }

    @Test
    @DisplayName("An admin without an organization falls back to their own datasets")
    void adminWithoutOrganizationSeesOwnDatasets() {
        AuthPrincipal admin = new AuthPrincipal(individualId, UserRole.COMPANY_ADMIN, null, null, null);

        assertEquals(List.of(individualDataset), DatasetScope.visibleDatasets(repository, admin));
    }

    private UUID versionIdOf(Dataset dataset) {
        return repository.findVersionsByDatasetId(dataset.id()).get(0).id();
    }

    private static Dataset dataset(UUID ownerId, UUID organizationId, String name) {
        Instant now = Instant.now();
        return new Dataset(UUID.randomUUID(), UUID.randomUUID(), null, name, null, now, now, ownerId, organizationId);
    }

    private static DatasetVersion version(Dataset dataset) {
        Instant now = Instant.now();
        return new DatasetVersion(UUID.randomUUID(), dataset.id(), "v1", null, "file.csv", null, 1L,
                VersionStatus.READY, null, now, now);
    }

    private static final class InMemoryDatasetRepository implements DatasetRepository {
        private final List<Dataset> datasets;
        private final List<DatasetVersion> versions;

        private InMemoryDatasetRepository(List<Dataset> datasets, List<DatasetVersion> versions) {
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
            return 0L;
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
