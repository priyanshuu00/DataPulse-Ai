package com.datapulse.ai.infrastructure.repository;

import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.VersionStatus;
import com.datapulse.ai.core.ports.DatasetRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class InMemoryDatasetRepository implements DatasetRepository {

    private final Map<UUID, Dataset> datasets = new ConcurrentHashMap<>();
    private final Map<UUID, DatasetVersion> versions = new ConcurrentHashMap<>();

    @Override
    public Dataset save(Dataset dataset) {
        UUID id = dataset.id() != null ? dataset.id() : UUID.randomUUID();
        Dataset toSave = new Dataset(
            id,
            dataset.workspaceId(),
            dataset.dataSourceId(),
            dataset.name(),
            dataset.description(),
            dataset.createdAt() != null ? dataset.createdAt() : java.time.Instant.now(),
            java.time.Instant.now()
        );
        datasets.put(id, toSave);
        return toSave;
    }

    @Override
    public Optional<Dataset> findById(UUID id) {
        return Optional.ofNullable(datasets.get(id));
    }

    @Override
    public List<Dataset> findByWorkspaceId(UUID workspaceId) {
        return datasets.values().stream()
            .filter(d -> workspaceId.equals(d.workspaceId()))
            .collect(Collectors.toList());
    }

    @Override
    public DatasetVersion saveVersion(DatasetVersion version) {
        UUID id = version.id() != null ? version.id() : UUID.randomUUID();
        DatasetVersion toSave = new DatasetVersion(
            id,
            version.datasetId(),
            version.semanticVersion(),
            version.schemaId(),
            version.originalFilename(),
            version.storageObject(),
            version.rowCount(),
            version.status(),
            version.createdBy(),
            version.createdAt() != null ? version.createdAt() : java.time.Instant.now(),
            version.updatedAt() != null ? version.updatedAt() : java.time.Instant.now()
        );
        versions.put(id, toSave);
        return toSave;
    }

    @Override
    public Optional<DatasetVersion> findVersionById(UUID versionId) {
        return Optional.ofNullable(versions.get(versionId));
    }

    @Override
    public List<DatasetVersion> findVersionsByDatasetId(UUID datasetId) {
        return versions.values().stream()
            .filter(v -> datasetId.equals(v.datasetId()))
            .collect(Collectors.toList());
    }
    
    @Override
    public long countVersionsByStatus(VersionStatus status) {
        return versions.values().stream()
            .filter(v -> status.equals(v.status()))
            .count();
    }

    @Override
    public void deleteById(UUID id) {
        datasets.remove(id);
        versions.values().removeIf(v -> id.equals(v.datasetId()));
    }
    
    @Override
    public List<Dataset> findAll() {
        return new ArrayList<>(datasets.values());
    }

    @Override
    public List<DatasetVersion> findAllVersions() {
        return new ArrayList<>(versions.values());
    }

    @Override
    public long getTotalStorageBytes() {
        return versions.values().stream()
                .filter(v -> v.storageObject() != null)
                .mapToLong(v -> v.storageObject().size())
                .sum();
    }

    @Override
    public synchronized boolean updateVersionStatusConditionally(UUID versionId, VersionStatus newStatus, VersionStatus expectedStatus) {
        DatasetVersion current = versions.get(versionId);
        if (current != null && current.status() == expectedStatus) {
            DatasetVersion updated = new DatasetVersion(
                    current.id(),
                    current.datasetId(),
                    current.semanticVersion(),
                    current.schemaId(),
                    current.originalFilename(),
                    current.storageObject(),
                    current.rowCount(),
                    newStatus,
                    current.createdBy(),
                    current.createdAt(),
                    java.time.Instant.now()
            );
            versions.put(versionId, updated);
            return true;
        }
        return false;
    }

    @Override
    public synchronized boolean completeVersionProcessing(UUID versionId, VersionStatus newStatus, VersionStatus expectedStatus, UUID schemaId, Long rowCount) {
        DatasetVersion current = versions.get(versionId);
        if (current != null && current.status() == expectedStatus) {
            DatasetVersion updated = new DatasetVersion(
                    current.id(),
                    current.datasetId(),
                    current.semanticVersion(),
                    schemaId,
                    current.originalFilename(),
                    current.storageObject(),
                    rowCount,
                    newStatus,
                    current.createdBy(),
                    current.createdAt(),
                    java.time.Instant.now()
            );
            versions.put(versionId, updated);
            return true;
        }
        return false;
    }

    @Override
    public synchronized List<DatasetVersion> findStaleVersions(List<VersionStatus> statuses, java.time.Instant threshold) {
        return versions.values().stream()
                .filter(v -> statuses.contains(v.status()))
                .filter(v -> v.updatedAt() != null && v.updatedAt().isBefore(threshold))
                .collect(Collectors.toList());
    }
}
