package com.datapulse.ai.core.services;

import com.datapulse.ai.core.domain.*;
import com.datapulse.ai.core.ports.DatasetEventPublisher;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort;
import com.datapulse.ai.core.ports.ObjectStoragePort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class DatasetIngestionModeTest {

    private StubDatasetRepository datasetRepository;
    private StubObjectStoragePort storagePort;
    private StubSchemaRepository schemaRepository;
    private TrackingEventPublisher eventPublisher;
    private DatasetIngestionService ingestionService;
    private UUID datasetId;
    private UUID workspaceId;

    @BeforeEach
    void setUp() {
        datasetRepository = new StubDatasetRepository();
        storagePort = new StubObjectStoragePort();
        schemaRepository = new StubSchemaRepository();
        eventPublisher = new TrackingEventPublisher();
        VersionManagementService versionManagementService = new VersionManagementService();
        DynamicSchemaInferenceService schemaInferenceService = new DynamicSchemaInferenceService();

        ingestionService = new DatasetIngestionService(
                storagePort,
                datasetRepository,
                versionManagementService,
                eventPublisher,
                schemaRepository,
                schemaInferenceService
        );

        datasetId = UUID.randomUUID();
        workspaceId = UUID.randomUUID();
        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Test Dataset", "Desc", Instant.now(), Instant.now());
        datasetRepository.save(dataset);
    }

    @Test
    @DisplayName("1. Async Ingestion Mode (X-Processing-Mode: async): Leaves version in UPLOADED status and queues outbox event")
    void testIngestFile_AsyncMode_LeavesStatusUploaded() {
        String csvContent = "id,name,age\n1,Alice,30\n2,Bob,25\n";
        byte[] bytes = csvContent.getBytes(StandardCharsets.UTF_8);

        DatasetVersion version = ingestionService.ingestFile(
                datasetId,
                "users.csv",
                new ByteArrayInputStream(bytes),
                "text/csv",
                bytes.length,
                "corr-async-1",
                "trace-async-1",
                true // asyncMode = true
        );

        assertNotNull(version);
        assertEquals(VersionStatus.UPLOADED, version.status(), "Async mode must leave status as UPLOADED for worker processing");
        assertNull(version.schemaId(), "Async mode should not persist schema synchronously");
        assertEquals(1, eventPublisher.createdEvents.size(), "Event must be queued for outbox publishing");
        assertEquals("corr-async-1", eventPublisher.createdEvents.get(0).correlationId);
    }

    @Test
    @DisplayName("2. Sync Ingestion Mode (default): Infers schema immediately and sets status to READY (zero regression)")
    void testIngestFile_SyncMode_SetsStatusReady() {
        String csvContent = "id,name,score\n1,Alice,95.5\n2,Bob,88.0\n";
        byte[] bytes = csvContent.getBytes(StandardCharsets.UTF_8);

        DatasetVersion version = ingestionService.ingestFile(
                datasetId,
                "scores.csv",
                new ByteArrayInputStream(bytes),
                "text/csv",
                bytes.length,
                "corr-sync-1",
                "trace-sync-1",
                false // asyncMode = false
        );

        assertNotNull(version);
        assertEquals(VersionStatus.READY, version.status(), "Sync mode must infer schema and set status to READY immediately");
        assertNotNull(version.schemaId(), "Sync mode must persist inferred schema");
        assertEquals(2L, version.rowCount());
        assertEquals(1, eventPublisher.createdEvents.size(), "Event must still be published for worker awareness");
    }

    // =========================================================================
    // Test Stubs
    // =========================================================================

    static class StubDatasetRepository implements DatasetRepository {
        final Map<UUID, Dataset> datasets = new HashMap<>();
        final Map<UUID, DatasetVersion> versions = new HashMap<>();

        @Override
        public Dataset save(Dataset dataset) {
            datasets.put(dataset.id(), dataset);
            return dataset;
        }

        @Override
        public Optional<Dataset> findById(UUID id) { return Optional.ofNullable(datasets.get(id)); }
        @Override
        public List<Dataset> findByWorkspaceId(UUID workspaceId) { return Collections.emptyList(); }
        @Override
        public DatasetVersion saveVersion(DatasetVersion version) {
            versions.put(version.id(), version);
            return version;
        }
        @Override
        public Optional<DatasetVersion> findVersionById(UUID versionId) { return Optional.ofNullable(versions.get(versionId)); }
        @Override
        public List<DatasetVersion> findVersionsByDatasetId(UUID datasetId) {
            return versions.values().stream().filter(v -> datasetId.equals(v.datasetId())).toList();
        }
        @Override
        public long countVersionsByStatus(VersionStatus status) { return 0; }
        @Override
        public List<DatasetVersion> findAllVersions() { return new ArrayList<>(versions.values()); }
        @Override
        public long getTotalStorageBytes() { return 0; }
        @Override
        public List<Dataset> findAll() { return new ArrayList<>(datasets.values()); }
        @Override
        public void deleteById(UUID id) { datasets.remove(id); }
    }

    static class StubObjectStoragePort implements ObjectStoragePort {
        final Map<String, byte[]> storage = new HashMap<>();

        @Override
        public StorageObject uploadFile(String bucket, String objectKey, InputStream stream, String contentType, long size) {
            try {
                byte[] data = stream.readAllBytes();
                storage.put(objectKey, data);
                return new StorageObject(
                        bucket, objectKey, "file:///" + objectKey, "etag-test", (long) data.length, contentType, "sha256-test", StorageProvider.MINIO
                );
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public InputStream openStream(StorageObject storageObject) {
            byte[] data = storage.get(storageObject.objectKey());
            if (data == null) {
                return new ByteArrayInputStream(new byte[0]);
            }
            return new ByteArrayInputStream(data);
        }

        @Override
        public InputStream openStream(String bucket, String objectKey) {
            byte[] data = storage.get(objectKey);
            if (data == null) {
                return new ByteArrayInputStream(new byte[0]);
            }
            return new ByteArrayInputStream(data);
        }

        @Override
        public void delete(StorageObject storageObject) {
            storage.remove(storageObject.objectKey());
        }
    }

    static class StubSchemaRepository implements DatasetSchemaRepositoryPort {
        final Map<UUID, DatasetSchema> schemas = new HashMap<>();

        @Override
        public DatasetSchema save(DatasetSchema schema) {
            schemas.put(schema.id(), schema);
            return schema;
        }

        @Override
        public Optional<DatasetSchema> findByVersionId(UUID versionId) {
            return schemas.values().stream().filter(s -> versionId.equals(s.versionId())).findFirst();
        }
    }

    static class TrackingEventPublisher implements DatasetEventPublisher {
        record EventRecord(DatasetVersion version, String correlationId, String traceId) {}
        final List<EventRecord> createdEvents = new ArrayList<>();

        @Override
        public void publishVersionCreatedEvent(DatasetVersion version, String correlationId, String traceId) {
            createdEvents.add(new EventRecord(version, correlationId, traceId));
        }

        @Override
        public void publishValidationCompletedEvent(DatasetVersion version, boolean passed, String correlationId, String traceId) {}
    }
}
