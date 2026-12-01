package com.datapulse.ai.core.services;

import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.StorageObject;
import com.datapulse.ai.core.domain.VersionStatus;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.ObjectStoragePort;
import com.datapulse.ai.shared.exception.ConflictException;
import com.datapulse.ai.shared.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public class DatasetDeletionService {

    private static final Logger log = LoggerFactory.getLogger(DatasetDeletionService.class);

    private final DatasetRepository datasetRepository;
    private final ObjectStoragePort storagePort;

    public DatasetDeletionService(DatasetRepository datasetRepository, ObjectStoragePort storagePort) {
        this.datasetRepository = datasetRepository;
        this.storagePort = storagePort;
    }

    public void deleteDataset(UUID datasetId) {
        datasetRepository.findById(datasetId)
                .orElseThrow(() -> new ResourceNotFoundException("Dataset not found: " + datasetId));

        List<DatasetVersion> versions = datasetRepository.findVersionsByDatasetId(datasetId);

        boolean processing = versions.stream()
                .map(DatasetVersion::status)
                .anyMatch(status -> status == VersionStatus.VALIDATING || status == VersionStatus.PROCESSING);
        if (processing) {
            throw new ConflictException("Cannot delete dataset while processing is in progress");
        }

        List<StorageObject> storageObjects = versions.stream()
                .map(DatasetVersion::storageObject)
                .filter(Objects::nonNull)
                .toList();

        datasetRepository.deleteById(datasetId);

        // Best-effort: a missing or corrupted file must never block metadata deletion.
        for (StorageObject storageObject : storageObjects) {
            try {
                storagePort.delete(storageObject);
            } catch (Exception ex) {
                log.warn("Failed to delete stored object '{}' for dataset {}: {}",
                        storageObject.objectKey(), datasetId, ex.getMessage());
            }
        }
    }
}
