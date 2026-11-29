package com.datapulse.ai.core.services;

import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.StorageObject;
import com.datapulse.ai.core.domain.VersionStatus;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.ObjectStoragePort;

import com.datapulse.ai.core.ports.DatasetEventPublisher;

import java.io.InputStream;
import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;

public class DatasetIngestionService {

    private final ObjectStoragePort storagePort;
    private final DatasetRepository datasetRepository;
    private final VersionManagementService versionManagementService;
    private final DatasetEventPublisher eventPublisher;
    private final com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort schemaRepositoryPort;
    private final DynamicSchemaInferenceService schemaInferenceService;

    public DatasetIngestionService(ObjectStoragePort storagePort, 
                                   DatasetRepository datasetRepository, 
                                   VersionManagementService versionManagementService, 
                                   DatasetEventPublisher eventPublisher) {
        this(storagePort, datasetRepository, versionManagementService, eventPublisher, null, new DynamicSchemaInferenceService());
    }

    public DatasetIngestionService(ObjectStoragePort storagePort, 
                                   DatasetRepository datasetRepository, 
                                   VersionManagementService versionManagementService, 
                                   DatasetEventPublisher eventPublisher,
                                   com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort schemaRepositoryPort) {
        this(storagePort, datasetRepository, versionManagementService, eventPublisher, schemaRepositoryPort, new DynamicSchemaInferenceService());
    }

    public DatasetIngestionService(ObjectStoragePort storagePort, 
                                   DatasetRepository datasetRepository, 
                                   VersionManagementService versionManagementService, 
                                   DatasetEventPublisher eventPublisher,
                                   com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort schemaRepositoryPort,
                                   DynamicSchemaInferenceService schemaInferenceService) {
        this.storagePort = storagePort;
        this.datasetRepository = datasetRepository;
        this.versionManagementService = versionManagementService;
        this.eventPublisher = eventPublisher;
        this.schemaRepositoryPort = schemaRepositoryPort;
        this.schemaInferenceService = schemaInferenceService != null ? schemaInferenceService : new DynamicSchemaInferenceService();
    }

    public DatasetVersion ingestFile(UUID datasetId, String originalFilename, InputStream stream, String contentType, long size, String correlationId, String traceId) {
        return ingestFile(datasetId, originalFilename, stream, contentType, size, correlationId, traceId, false);
    }

    public DatasetVersion ingestFile(UUID datasetId, String originalFilename, InputStream stream, String contentType, long size, String correlationId, String traceId, boolean asyncMode) {
        Dataset dataset = datasetRepository.findById(datasetId)
                .orElseThrow(() -> new com.datapulse.ai.shared.exception.ResourceNotFoundException("Dataset not found: " + datasetId));

        // Generate deterministic key
        UUID versionId = UUID.randomUUID();
        String yearMonth = YearMonth.now().toString().replace("-", "/"); // e.g. 2026/07
        String extension = getExtension(originalFilename);
        
        String objectKey = String.format("datasets/%s/%s/%s/%s/data%s", 
                dataset.workspaceId(), datasetId, versionId, yearMonth, extension);

        // Upload to storage (Checksum is generated internally by the port)
        StorageObject storageObject = storagePort.uploadFile("datapulse-raw", objectKey, stream, contentType, size);

        // Determine Semantic Version using VersionManagementService
        java.util.List<DatasetVersion> existingVersions = datasetRepository.findVersionsByDatasetId(datasetId);
        DatasetVersion latestVersion = existingVersions.isEmpty() ? null : existingVersions.get(existingVersions.size() - 1);
        String semanticVersion = versionManagementService.calculateNextVersion(latestVersion, false);

        UUID schemaId = null;
        Long rowCount = null;
        VersionStatus status = VersionStatus.UPLOADED;

        // In synchronous mode (default), infer schema immediately to maintain zero regression
        if (!asyncMode && schemaRepositoryPort != null && storageObject != null && originalFilename != null) {
            String lower = originalFilename.toLowerCase();
            try {
                DynamicSchemaInferenceService.InferredSchemaResult inferred = null;
                if (lower.endsWith(".csv")) {
                    try (InputStream is = storagePort.openStream(storageObject)) {
                        inferred = schemaInferenceService.inferCsvSchema(is);
                    }
                } else if (lower.endsWith(".json")) {
                    try (InputStream is = storagePort.openStream(storageObject)) {
                        inferred = schemaInferenceService.inferJsonSchema(is);
                    }
                }

                if (inferred != null && inferred.getColumns() != null && !inferred.getColumns().isEmpty()) {
                    schemaId = UUID.randomUUID();
                    com.datapulse.ai.core.domain.DatasetSchema schema = new com.datapulse.ai.core.domain.DatasetSchema(
                            schemaId,
                            datasetId,
                            versionId,
                            inferred.getColumns()
                    );
                    schemaRepositoryPort.save(schema);
                    status = VersionStatus.READY;
                    rowCount = inferred.getRowCount();
                } else if (inferred != null) {
                    rowCount = inferred.getRowCount();
                }
            } catch (Exception ignored) {
            }
        }

        DatasetVersion version = new DatasetVersion(
                versionId,
                datasetId,
                semanticVersion,
                schemaId,
                originalFilename,
                storageObject,
                rowCount,
                status,
                null,
                Instant.now(),
                Instant.now()
        );

        DatasetVersion savedVersion = datasetRepository.saveVersion(version);
        
        // Publish Event
        eventPublisher.publishVersionCreatedEvent(savedVersion, correlationId, traceId);
        
        return savedVersion;
    }
    
    private String getExtension(String filename) {
        if (filename == null || !filename.contains(".")) return "";
        return filename.substring(filename.lastIndexOf("."));
    }
}
