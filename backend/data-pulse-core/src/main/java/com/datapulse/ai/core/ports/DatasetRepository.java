package com.datapulse.ai.core.ports;

import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.VersionStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DatasetRepository {
    Dataset save(Dataset dataset);
    Optional<Dataset> findById(UUID id);
    List<Dataset> findByWorkspaceId(UUID workspaceId);

    DatasetVersion saveVersion(DatasetVersion version);
    Optional<DatasetVersion> findVersionById(UUID versionId);
    List<DatasetVersion> findVersionsByDatasetId(UUID datasetId);

    long countVersionsByStatus(VersionStatus status);
    List<DatasetVersion> findAllVersions();
    long getTotalStorageBytes();

    List<Dataset> findAll();
    void deleteById(UUID id);

    default List<Dataset> findByOwnerId(UUID ownerId) {
        return findAll().stream().filter(dataset -> ownerId.equals(dataset.ownerId())).toList();
    }

    default List<Dataset> findByOrganizationId(UUID organizationId) {
        return findAll().stream().filter(dataset -> organizationId.equals(dataset.organizationId())).toList();
    }

    default boolean updateVersionStatusConditionally(UUID versionId, VersionStatus newStatus, VersionStatus expectedStatus) {
        return false;
    }

    default boolean completeVersionProcessing(UUID versionId, VersionStatus newStatus, VersionStatus expectedStatus, UUID schemaId, Long rowCount) {
        return false;
    }

    default java.util.List<DatasetVersion> findStaleVersions(java.util.List<VersionStatus> statuses, java.time.Instant threshold) {
        return java.util.Collections.emptyList();
    }
}
