package com.datapulse.ai.security;

import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.UserRole;
import com.datapulse.ai.core.ports.DatasetRepository;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Tenant-scoped views over the dataset repository. Aggregate endpoints must use these
 * instead of findAll()/findAllVersions() so one tenant never sees another tenant's data.
 */
public final class DatasetScope {

    private DatasetScope() {}

    public static List<Dataset> visibleDatasets(DatasetRepository repository, AuthPrincipal user) {
        if (user.role() == UserRole.COMPANY_ADMIN && user.organizationId() != null) {
            return repository.findByOrganizationId(user.organizationId());
        }
        return repository.findByOwnerId(user.id());
    }

    public static List<DatasetVersion> visibleVersions(DatasetRepository repository, AuthPrincipal user) {
        Set<UUID> datasetIds = visibleDatasets(repository, user).stream()
                .map(Dataset::id)
                .collect(Collectors.toSet());
        return repository.findAllVersions().stream()
                .filter(version -> datasetIds.contains(version.datasetId()))
                .toList();
    }

    public static boolean canReadVersion(DatasetRepository repository, AuthPrincipal user, UUID versionId) {
        return repository.findVersionById(versionId)
                .map(version -> repository.findById(version.datasetId())
                        .map(dataset -> DatasetAccessPolicy.canRead(user, dataset.ownerId(), dataset.organizationId()))
                        .orElse(false))
                .orElse(false);
    }
}
