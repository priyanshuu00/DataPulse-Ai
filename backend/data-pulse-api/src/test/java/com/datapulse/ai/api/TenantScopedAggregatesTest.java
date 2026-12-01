package com.datapulse.ai.api;

import com.datapulse.ai.api.controller.PipelineController;
import com.datapulse.ai.api.controller.QualityController;
import com.datapulse.ai.api.controller.RecommendationsController;
import com.datapulse.ai.api.service.DashboardService;
import com.datapulse.ai.core.domain.DataQualityRule;
import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.DatasetSchema;
import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.RecommendationSource;
import com.datapulse.ai.core.domain.RuleRecommendation;
import com.datapulse.ai.core.domain.StorageObject;
import com.datapulse.ai.core.domain.StorageProvider;
import com.datapulse.ai.core.domain.UserRole;
import com.datapulse.ai.core.domain.VersionStatus;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort;
import com.datapulse.ai.core.services.DataQualityRecommendationService;
import com.datapulse.ai.security.AuthPrincipal;
import com.datapulse.ai.shared.dto.DashboardSummaryResponse;
import com.datapulse.ai.shared.dto.PipelineJobResponse;
import com.datapulse.ai.shared.dto.QualitySummaryResponse;
import com.datapulse.ai.shared.dto.RuleRecommendationResponse;
import com.datapulse.ai.shared.exception.ForbiddenException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Aggregate endpoints must never include another tenant's datasets or versions. */
class TenantScopedAggregatesTest {

    private final UUID individualId = UUID.randomUUID();
    private final UUID otherIndividualId = UUID.randomUUID();
    private final UUID employeeId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();
    private final UUID acmeOrg = UUID.randomUUID();
    private final UUID otherOrg = UUID.randomUUID();

    private final Dataset ownDataset = dataset(individualId, null, "mine");
    private final Dataset otherIndividualDataset = dataset(otherIndividualId, null, "theirs");
    private final Dataset acmeEmployeeDataset = dataset(employeeId, acmeOrg, "acme-employee");
    private final Dataset acmeAdminDataset = dataset(adminId, acmeOrg, "acme-admin");
    private final Dataset otherOrgDataset = dataset(otherIndividualId, otherOrg, "other-org");

    private final DatasetVersion ownVersion = version(ownDataset, VersionStatus.READY, 100L);
    private final DatasetVersion otherIndividualVersion = version(otherIndividualDataset, VersionStatus.FAILED, 500L);
    private final DatasetVersion acmeEmployeeVersion = version(acmeEmployeeDataset, VersionStatus.PROCESSING, 300L);
    private final DatasetVersion acmeAdminVersion = version(acmeAdminDataset, VersionStatus.READY, 300L);
    private final DatasetVersion otherOrgVersion = version(otherOrgDataset, VersionStatus.READY, 300L);

    private final DatasetRepository datasetRepository = new InMemoryDatasetRepository(
            List.of(ownDataset, otherIndividualDataset, acmeEmployeeDataset, acmeAdminDataset, otherOrgDataset),
            List.of(ownVersion, otherIndividualVersion, acmeEmployeeVersion, acmeAdminVersion, otherOrgVersion));

    private final DatasetSchemaRepositoryPort schemaRepository = new DatasetSchemaRepositoryPort() {
        @Override
        public DatasetSchema save(DatasetSchema schema) {
            return schema;
        }

        @Override
        public Optional<DatasetSchema> findByVersionId(UUID versionId) {
            return Optional.of(new DatasetSchema(UUID.randomUUID(), null, versionId, List.of()));
        }
    };

    private StubRecommendationService recommendationService;

    @BeforeEach
    void setUp() {
        recommendationService = new StubRecommendationService();
        // Own version carries a schema so recommendation/quality aggregates actually run.
        // (Storage size on the other individual's version proves scoping of the byte total.)
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Dashboard totals only include the caller's own datasets and versions")
    void dashboardIsTenantScoped() {
        authenticate(new AuthPrincipal(individualId, UserRole.INDIVIDUAL, null, null, null));

        DashboardSummaryResponse summary = new DashboardService(
                datasetRepository, schemaRepository, recommendationService, "bucket", "http://localhost:9000")
                .getDashboardSummary();

        assertEquals(1, summary.totalDatasets());
        assertEquals(1, summary.readyJobs());
        assertEquals(0, summary.failedJobs(), "another tenant's FAILED version must not be counted");
        assertEquals(100L, summary.storageUsedBytes(), "another tenant's bytes must not be counted");
    }

    @Test
    @DisplayName("Pipeline jobs and cluster health only include the caller's own versions")
    void pipelineIsTenantScoped() {
        authenticate(new AuthPrincipal(individualId, UserRole.INDIVIDUAL, null, null, null));
        PipelineController controller = new PipelineController(
                datasetRepository, "datapulse.datasets.events", "http://localhost:9000", "bucket");

        List<PipelineJobResponse> jobs = controller.getPipelineJobs().getBody();

        assertEquals(1, jobs.size());
        assertEquals(ownDataset.id(), jobs.get(0).datasetId());
        assertEquals("STANDBY", controller.getClusterHealth().getBody().sparkStatus(),
                "another tenant's PROCESSING version must not make the cluster look active");
    }

    @Test
    @DisplayName("Company admin only aggregates their own organization")
    void dashboardIsScopedToAdminOrganization() {
        authenticate(new AuthPrincipal(adminId, UserRole.COMPANY_ADMIN, acmeOrg, null, null));

        DashboardSummaryResponse summary = new DashboardService(
                datasetRepository, schemaRepository, recommendationService, "bucket", "http://localhost:9000")
                .getDashboardSummary();

        assertEquals(2, summary.totalDatasets(), "only the two acme datasets are visible");
    }

    @Test
    @DisplayName("Recommendation list only includes the caller's own versions")
    void recommendationsAreTenantScoped() {
        authenticate(new AuthPrincipal(individualId, UserRole.INDIVIDUAL, null, null, null));
        RecommendationsController controller = new RecommendationsController(
                datasetRepository, schemaRepository, recommendationService);

        List<RuleRecommendationResponse> responses = controller.getAllRecommendations(null).getBody();

        assertEquals(1, responses.size());
        assertEquals(List.of(ownVersion.id()), recommendationService.calls);
    }

    @Test
    @DisplayName("Requesting another tenant's version recommendations is forbidden")
    void recommendationsRejectAnotherTenantsVersion() {
        authenticate(new AuthPrincipal(individualId, UserRole.INDIVIDUAL, null, null, null));
        RecommendationsController controller = new RecommendationsController(
                datasetRepository, schemaRepository, recommendationService);

        assertThrows(ForbiddenException.class,
                () -> controller.getAllRecommendations(otherIndividualVersion.id()));
        assertTrue(recommendationService.calls.isEmpty());
    }

    @Test
    @DisplayName("Quality summary only counts rules from the caller's own versions")
    void qualitySummaryIsTenantScoped() {
        authenticate(new AuthPrincipal(individualId, UserRole.INDIVIDUAL, null, null, null));
        QualityController controller = new QualityController(
                datasetRepository, schemaRepository, recommendationService);

        QualitySummaryResponse summary = controller.getQualitySummary().getBody();

        assertEquals(1, summary.totalRules(), "rules from other tenants must not be aggregated");
        assertEquals(List.of(ownVersion.id()), recommendationService.calls);
    }

    private void authenticate(AuthPrincipal principal) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private static Dataset dataset(UUID ownerId, UUID organizationId, String name) {
        Instant now = Instant.now();
        return new Dataset(UUID.randomUUID(), UUID.randomUUID(), null, name, null, now, now, ownerId, organizationId);
    }

    private static DatasetVersion version(Dataset dataset, VersionStatus status, long storageSize) {
        Instant now = Instant.now();
        StorageObject storage = new StorageObject("bucket", "key", "uri", "etag", storageSize,
                "text/csv", "checksum", StorageProvider.MINIO);
        return new DatasetVersion(UUID.randomUUID(), dataset.id(), "v1", UUID.randomUUID(), "file.csv",
                storage, 10L, status, "test", now, now);
    }

    private static RuleRecommendation recommendation() {
        return new RuleRecommendation(UUID.randomUUID(),
                new DataQualityRule("email", "NOT_NULL", Map.of()),
                "explanation", 0.9, RecommendationSource.RULE_ENGINE, Instant.now());
    }

    private static final class StubRecommendationService extends DataQualityRecommendationService {
        private final List<UUID> calls = new ArrayList<>();

        private StubRecommendationService() {
            super(null, null, null);
        }

        @Override
        public List<RuleRecommendation> generateRecommendations(UUID versionId) {
            calls.add(versionId);
            return List.of(recommendation());
        }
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
