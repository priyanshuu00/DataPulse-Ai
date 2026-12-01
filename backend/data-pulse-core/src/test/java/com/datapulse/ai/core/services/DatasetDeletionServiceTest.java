package com.datapulse.ai.core.services;

import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.StorageObject;
import com.datapulse.ai.core.domain.StorageProvider;
import com.datapulse.ai.core.domain.VersionStatus;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.ObjectStoragePort;
import com.datapulse.ai.shared.exception.ConflictException;
import com.datapulse.ai.shared.exception.ResourceNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatasetDeletionServiceTest {

    private StubDatasetRepository datasetRepository;
    private StubObjectStoragePort storagePort;
    private DatasetDeletionService deletionService;
    private UUID datasetId;

    @BeforeEach
    void setUp() {
        datasetRepository = new StubDatasetRepository();
        storagePort = new StubObjectStoragePort();
        deletionService = new DatasetDeletionService(datasetRepository, storagePort);
        datasetId = UUID.randomUUID();
        datasetRepository.save(new Dataset(datasetId, UUID.randomUUID(), UUID.randomUUID(),
                "Deletion Test", "Desc", Instant.now(), Instant.now()));
    }

    @Test
    @DisplayName("Deleting a READY dataset removes metadata and stored object")
    void deletesReadyDatasetAndStorageObject() {
        datasetRepository.saveVersion(version(VersionStatus.READY, "datasets/key-ready.csv"));

        deletionService.deleteDataset(datasetId);

        assertTrue(datasetRepository.findById(datasetId).isEmpty());
        assertTrue(datasetRepository.findVersionsByDatasetId(datasetId).isEmpty());
        assertEquals(List.of("datasets/key-ready.csv"), storagePort.deletedKeys);
    }

    @Test
    @DisplayName("Deleting a FAILED dataset succeeds even when the stored file is missing")
    void deletesFailedDatasetWhenStorageFileIsMissing() {
        datasetRepository.saveVersion(version(VersionStatus.FAILED, "datasets/missing.csv"));
        storagePort.failOnDelete = true;

        deletionService.deleteDataset(datasetId);

        assertTrue(datasetRepository.findById(datasetId).isEmpty());
        assertEquals(1, storagePort.deleteAttempts);
    }

    @Test
    @DisplayName("Unknown dataset id raises ResourceNotFoundException")
    void unknownDatasetThrowsNotFound() {
        assertThrows(ResourceNotFoundException.class,
                () -> deletionService.deleteDataset(UUID.randomUUID()));
    }

    @Test
    @DisplayName("PROCESSING dataset cannot be deleted")
    void processingDatasetIsRejected() {
        datasetRepository.saveVersion(version(VersionStatus.PROCESSING, "datasets/processing.csv"));

        ConflictException ex = assertThrows(ConflictException.class,
                () -> deletionService.deleteDataset(datasetId));

        assertEquals("Cannot delete dataset while processing is in progress", ex.getMessage());
        assertTrue(datasetRepository.findById(datasetId).isPresent());
        assertFalse(storagePort.deletedKeys.contains("datasets/processing.csv"));
    }

    @Test
    @DisplayName("VALIDATING dataset cannot be deleted")
    void validatingDatasetIsRejected() {
        datasetRepository.saveVersion(version(VersionStatus.VALIDATING, "datasets/validating.csv"));

        assertThrows(ConflictException.class, () -> deletionService.deleteDataset(datasetId));
        assertTrue(datasetRepository.findById(datasetId).isPresent());
    }

    private DatasetVersion version(VersionStatus status, String objectKey) {
        return new DatasetVersion(
                UUID.randomUUID(),
                datasetId,
                "v1",
                null,
                "file.csv",
                new StorageObject("datapulse-raw", objectKey, "file:///" + objectKey, "etag", 10L,
                        "text/csv", "checksum", StorageProvider.MINIO),
                status == VersionStatus.READY ? 10L : null,
                status,
                "tester",
                Instant.now(),
                Instant.now()
        );
    }

    static class StubDatasetRepository implements DatasetRepository {
        final Map<UUID, Dataset> datasets = new HashMap<>();
        final Map<UUID, DatasetVersion> versions = new HashMap<>();

        @Override
        public Dataset save(Dataset dataset) {
            datasets.put(dataset.id(), dataset);
            return dataset;
        }

        @Override
        public Optional<Dataset> findById(UUID id) {
            return Optional.ofNullable(datasets.get(id));
        }

        @Override
        public List<Dataset> findByWorkspaceId(UUID workspaceId) {
            return List.of();
        }

        @Override
        public DatasetVersion saveVersion(DatasetVersion version) {
            versions.put(version.id(), version);
            return version;
        }

        @Override
        public Optional<DatasetVersion> findVersionById(UUID versionId) {
            return Optional.ofNullable(versions.get(versionId));
        }

        @Override
        public List<DatasetVersion> findVersionsByDatasetId(UUID datasetId) {
            return versions.values().stream().filter(v -> datasetId.equals(v.datasetId())).toList();
        }

        @Override
        public long countVersionsByStatus(VersionStatus status) {
            return 0;
        }

        @Override
        public List<DatasetVersion> findAllVersions() {
            return new ArrayList<>(versions.values());
        }

        @Override
        public long getTotalStorageBytes() {
            return 0;
        }

        @Override
        public List<Dataset> findAll() {
            return new ArrayList<>(datasets.values());
        }

        @Override
        public void deleteById(UUID id) {
            datasets.remove(id);
            versions.values().removeIf(v -> id.equals(v.datasetId()));
        }
    }

    static class StubObjectStoragePort implements ObjectStoragePort {
        final List<String> deletedKeys = new ArrayList<>();
        int deleteAttempts = 0;
        boolean failOnDelete = false;

        @Override
        public StorageObject uploadFile(String bucket, String objectKey, InputStream stream, String contentType, long size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public InputStream openStream(StorageObject storageObject) {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public InputStream openStream(String bucket, String objectKey) {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public void delete(StorageObject storageObject) {
            deleteAttempts++;
            if (failOnDelete) {
                throw new ResourceNotFoundException("StorageObject", storageObject.objectKey());
            }
            deletedKeys.add(storageObject.objectKey());
        }
    }
}
