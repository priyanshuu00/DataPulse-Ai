package com.datapulse.ai.infrastructure.repository;

import com.datapulse.ai.infrastructure.entity.DatasetVersionEntity;
import com.datapulse.ai.core.domain.VersionStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface SpringDataDatasetVersionRepository
        extends JpaRepository<DatasetVersionEntity, UUID> {

    List<DatasetVersionEntity> findByDatasetId(UUID datasetId);

    List<DatasetVersionEntity> findByStatus(VersionStatus status);

    long countByStatus(VersionStatus status);

    @Query(value = "SELECT COALESCE(SUM(size), 0) FROM dataset_versions WHERE deleted_at IS NULL AND dataset_id IN (SELECT id FROM datasets WHERE deleted_at IS NULL)", nativeQuery = true)
    long getTotalStorageBytes();

    @Modifying
    @Transactional
    @Query(value = "UPDATE dataset_versions SET deleted_at = :deletedAt WHERE dataset_id = :datasetId AND deleted_at IS NULL", nativeQuery = true)
    int softDeleteByDatasetId(@Param("datasetId") UUID datasetId, @Param("deletedAt") Instant deletedAt);

    @Modifying
    @Transactional
    @Query(value = "UPDATE dataset_versions SET status = :newStatus, updated_at = :now WHERE id = :id AND status = :expectedStatus", nativeQuery = true)
    int updateStatusConditionallyRaw(@Param("id") UUID id, @Param("newStatus") String newStatus, @Param("expectedStatus") String expectedStatus, @Param("now") Instant now);

    default int updateStatusConditionally(UUID id, VersionStatus newStatus, VersionStatus expectedStatus, Instant now) {
        return updateStatusConditionallyRaw(id, newStatus.name(), expectedStatus.name(), now);
    }

    @Modifying
    @Transactional
    @Query(value = "UPDATE dataset_versions SET status = :newStatus, schema_id = :schemaId, row_count = :rowCount, updated_at = :now WHERE id = :id AND status = :expectedStatus", nativeQuery = true)
    int completeVersionProcessingRaw(@Param("id") UUID id, @Param("newStatus") String newStatus, @Param("expectedStatus") String expectedStatus, @Param("schemaId") UUID schemaId, @Param("rowCount") Long rowCount, @Param("now") Instant now);

    default int completeVersionProcessing(UUID id, VersionStatus newStatus, VersionStatus expectedStatus, UUID schemaId, Long rowCount, Instant now) {
        return completeVersionProcessingRaw(id, newStatus.name(), expectedStatus.name(), schemaId, rowCount, now);
    }

    List<DatasetVersionEntity> findByStatusInAndUpdatedAtBeforeAndDeletedAtIsNull(Collection<VersionStatus> statuses, Instant threshold);

    default List<DatasetVersionEntity> findStaleVersions(List<VersionStatus> statuses, Instant threshold) {
        return findByStatusInAndUpdatedAtBeforeAndDeletedAtIsNull(statuses, threshold);
    }

    // Native: @SQLRestriction hides soft-deleted rows from JPQL, but dataset deletion must clear them too.
    @Modifying
    @Transactional
    @Query(value = "DELETE FROM dataset_versions WHERE dataset_id = :datasetId", nativeQuery = true)
    int hardDeleteByDatasetId(@Param("datasetId") UUID datasetId);
}
