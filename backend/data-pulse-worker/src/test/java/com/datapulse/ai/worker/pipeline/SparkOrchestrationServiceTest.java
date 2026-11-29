package com.datapulse.ai.worker.pipeline;

import com.datapulse.ai.core.domain.*;
import com.datapulse.ai.core.ports.DataProcessorPort;
import com.datapulse.ai.core.ports.DatasetEventPublisher;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort;
import com.datapulse.ai.core.services.SparkOrchestrationService;
import com.datapulse.ai.infrastructure.repository.InMemoryDatasetRepository;
import com.datapulse.ai.worker.service.StaleJobRecoveryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SparkOrchestrationServiceTest {

    private InMemoryDatasetRepository datasetRepository;
    private StubSchemaRepository schemaRepository;
    private TrackingEventPublisher eventPublisher;
    private StubDataProcessor dataProcessor;
    private SparkOrchestrationService orchestrationService;

    @BeforeEach
    void setUp() {
        datasetRepository = new InMemoryDatasetRepository();
        schemaRepository = new StubSchemaRepository();
        eventPublisher = new TrackingEventPublisher();
        dataProcessor = new StubDataProcessor();
        orchestrationService = new SparkOrchestrationService(
                dataProcessor,
                datasetRepository,
                schemaRepository,
                eventPublisher
        );
    }

    private DatasetVersion createVersion(UUID datasetId, UUID versionId, VersionStatus status) {
        StorageObject storageObject = new StorageObject(
                "datapulse-raw",
                "datasets/" + datasetId + "/" + versionId + "/test.csv",
                "file:///tmp/test.csv",
                "etag-1",
                100L,
                "text/csv",
                "hash-1",
                StorageProvider.MINIO
        );
        DatasetVersion version = new DatasetVersion(
                versionId,
                datasetId,
                "1.0.0",
                null,
                "test.csv",
                storageObject,
                null,
                status,
                "test-user",
                Instant.now(),
                Instant.now()
        );
        return datasetRepository.saveVersion(version);
    }

    @Test
    @DisplayName("1. Successful processing transitions UPLOADED -> VALIDATING -> PROCESSING -> READY and publishes event")
    void testSuccessfulProcessing_FullStateTransition() {
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        createVersion(datasetId, versionId, VersionStatus.UPLOADED);

        DatasetSchema dummySchema = new DatasetSchema(UUID.randomUUID(), datasetId, versionId, List.of());
        dataProcessor.setResult(new ProcessingResult(versionId, dummySchema, 42L, 0L, 100L, "csv", 15L));

        orchestrationService.orchestrateProcessing(versionId, "corr-101", "trace-101");

        // Verify version updated in repository
        DatasetVersion updated = datasetRepository.findVersionById(versionId).orElseThrow();
        assertEquals(VersionStatus.READY, updated.status());
        assertEquals(42L, updated.rowCount());
        assertEquals(dummySchema.id(), updated.schemaId());

        // Verify schema saved
        assertTrue(schemaRepository.savedSchemas.containsKey(dummySchema.id()));

        // Verify completion event published
        assertEquals(1, eventPublisher.validationCompletedEvents.size());
        TrackingEventPublisher.ValidationCompletedRecord event = eventPublisher.validationCompletedEvents.get(0);
        assertEquals(versionId, event.version().id());
        assertTrue(event.passed());
        assertEquals("corr-101", event.correlationId());
        assertEquals("trace-101", event.traceId());
    }

    @Test
    @DisplayName("2. Idempotency: Dataset version already READY skips processing cleanly without reprocessing")
    void testIdempotency_AlreadyReady_NoOp() {
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        createVersion(datasetId, versionId, VersionStatus.READY);

        orchestrationService.orchestrateProcessing(versionId);

        // Processor should not have been called
        assertEquals(0, dataProcessor.invocationCount.get());
        assertEquals(0, eventPublisher.validationCompletedEvents.size());
    }

    @Test
    @DisplayName("3. Idempotency: Concurrent worker claim returns early without duplicate work")
    void testIdempotency_ConcurrentClaim_ReturnsEarly() {
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        // Version is already in PROCESSING status (claimed by another thread)
        createVersion(datasetId, versionId, VersionStatus.PROCESSING);

        orchestrationService.orchestrateProcessing(versionId);

        // Should return early without processing
        assertEquals(0, dataProcessor.invocationCount.get());
    }

    @Test
    @DisplayName("4. Processing failure transitions version to FAILED and rethrows exception")
    void testProcessingFailure_TransitionsToFailedAndRethrows() {
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        createVersion(datasetId, versionId, VersionStatus.UPLOADED);

        dataProcessor.setShouldFail(true);

        RuntimeException ex = assertThrows(RuntimeException.class, () ->
                orchestrationService.orchestrateProcessing(versionId)
        );
        assertTrue(ex.getMessage().contains("Failed to process dataset version"));

        DatasetVersion failedVersion = datasetRepository.findVersionById(versionId).orElseThrow();
        assertEquals(VersionStatus.FAILED, failedVersion.status());
        assertEquals(0, eventPublisher.validationCompletedEvents.size());
    }

    @Test
    @DisplayName("5. Version in FAILED state throws IllegalStateException on retry for DLQ handling")
    void testAlreadyFailed_RethrowsException() {
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        createVersion(datasetId, versionId, VersionStatus.FAILED);

        assertThrows(IllegalStateException.class, () ->
                orchestrationService.orchestrateProcessing(versionId)
        );
        assertEquals(0, dataProcessor.invocationCount.get());
    }

    @Test
    @DisplayName("6. StaleJobRecoveryService resets stale VALIDATING/PROCESSING jobs back to UPLOADED")
    void testStaleJobRecovery_ResetsToUploaded() {
        UUID datasetId = UUID.randomUUID();
        UUID versionId1 = UUID.randomUUID();
        UUID versionId2 = UUID.randomUUID();

        // Create versions with updatedAt 15 minutes ago
        StorageObject storageObject = new StorageObject("raw", "key", "uri", "etag", 10L, "text/csv", "h", StorageProvider.MINIO);
        Instant oldTime = Instant.now().minus(Duration.ofMinutes(15));

        DatasetVersion stale1 = new DatasetVersion(versionId1, datasetId, "1.0", null, "f1.csv", storageObject, null,
                VersionStatus.VALIDATING, "user", oldTime, oldTime);
        DatasetVersion stale2 = new DatasetVersion(versionId2, datasetId, "1.0", null, "f2.csv", storageObject, null,
                VersionStatus.PROCESSING, "user", oldTime, oldTime);

        datasetRepository.saveVersion(stale1);
        datasetRepository.saveVersion(stale2);

        StaleJobRecoveryService recoveryService = new StaleJobRecoveryService(datasetRepository, eventPublisher, 10);
        recoveryService.recoverStaleJobs();

        // Both versions should now be reset to UPLOADED
        assertEquals(VersionStatus.UPLOADED, datasetRepository.findVersionById(versionId1).orElseThrow().status());
        assertEquals(VersionStatus.UPLOADED, datasetRepository.findVersionById(versionId2).orElseThrow().status());

        // Both should have published re-queued events
        assertEquals(2, eventPublisher.versionCreatedEvents.size());
    }

    // =========================================================================
    // Test Stubs
    // =========================================================================

    static class StubDataProcessor implements DataProcessorPort {
        final AtomicInteger invocationCount = new AtomicInteger(0);
        private ProcessingResult result;
        private boolean shouldFail = false;

        void setResult(ProcessingResult result) { this.result = result; }
        void setShouldFail(boolean shouldFail) { this.shouldFail = shouldFail; }

        @Override
        public ProcessingResult processDataset(UUID datasetId, UUID versionId, StorageObject storageObject) {
            invocationCount.incrementAndGet();
            if (shouldFail) {
                throw new RuntimeException("Simulated data processing failure");
            }
            return result != null ? result : new ProcessingResult(
                    versionId,
                    new DatasetSchema(UUID.randomUUID(), datasetId, versionId, List.of()),
                    10L,
                    0L,
                    100L,
                    "csv",
                    10L
            );
        }
    }

    static class StubSchemaRepository implements DatasetSchemaRepositoryPort {
        final Map<UUID, DatasetSchema> savedSchemas = new HashMap<>();

        @Override
        public DatasetSchema save(DatasetSchema schema) {
            savedSchemas.put(schema.id(), schema);
            return schema;
        }

        @Override
        public Optional<DatasetSchema> findByVersionId(UUID versionId) {
            return savedSchemas.values().stream()
                    .filter(s -> versionId.equals(s.versionId()))
                    .findFirst();
        }
    }

    static class TrackingEventPublisher implements DatasetEventPublisher {
        record VersionCreatedRecord(DatasetVersion version, String correlationId, String traceId) {}
        record ValidationCompletedRecord(DatasetVersion version, boolean passed, String correlationId, String traceId) {}

        final List<VersionCreatedRecord> versionCreatedEvents = new ArrayList<>();
        final List<ValidationCompletedRecord> validationCompletedEvents = new ArrayList<>();

        @Override
        public void publishVersionCreatedEvent(DatasetVersion version, String correlationId, String traceId) {
            versionCreatedEvents.add(new VersionCreatedRecord(version, correlationId, traceId));
        }

        @Override
        public void publishValidationCompletedEvent(DatasetVersion version, boolean passed, String correlationId, String traceId) {
            validationCompletedEvents.add(new ValidationCompletedRecord(version, passed, correlationId, traceId));
        }
    }
}
