package com.datapulse.ai.api.controller;

import com.datapulse.ai.core.domain.VersionStatus;
import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.UserRole;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.ObjectStoragePort;
import com.datapulse.ai.security.AuthPrincipal;
import com.datapulse.ai.security.DatasetAccessPolicy;
import com.datapulse.ai.security.DatasetScope;
import com.datapulse.ai.security.SecurityUtils;
import com.datapulse.ai.shared.dto.DatasetCreateRequest;
import com.datapulse.ai.shared.dto.DatasetResponse;
import com.datapulse.ai.shared.dto.DatasetUpdateRequest;
import com.datapulse.ai.shared.exception.ForbiddenException;
import com.datapulse.ai.shared.exception.ResourceNotFoundException;
import com.datapulse.ai.shared.util.HeaderValidationUtils;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/datasets")
public class DatasetController {

    private final DatasetRepository datasetRepository;
    private final com.datapulse.ai.core.services.DatasetIngestionService ingestionService;
    private final com.datapulse.ai.core.services.DataQualityRecommendationService recommendationService;
    private final com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort schemaRepositoryPort;
    private final ObjectStoragePort storagePort;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final com.datapulse.ai.core.services.DatasetDeletionService deletionService;

    @org.springframework.beans.factory.annotation.Value("${datapulse.processing.mode:sync}")
    private String defaultProcessingMode;

    public DatasetController(DatasetRepository datasetRepository,
                             com.datapulse.ai.core.services.DatasetIngestionService ingestionService,
                             com.datapulse.ai.core.services.DataQualityRecommendationService recommendationService,
                             com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort schemaRepositoryPort,
                             ObjectStoragePort storagePort,
                             com.datapulse.ai.core.services.DatasetDeletionService deletionService) {
        this(datasetRepository, ingestionService, recommendationService, schemaRepositoryPort, storagePort, new com.fasterxml.jackson.databind.ObjectMapper(), deletionService);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DatasetController(DatasetRepository datasetRepository,
                             com.datapulse.ai.core.services.DatasetIngestionService ingestionService,
                             com.datapulse.ai.core.services.DataQualityRecommendationService recommendationService,
                             com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort schemaRepositoryPort,
                             ObjectStoragePort storagePort,
                             com.fasterxml.jackson.databind.ObjectMapper objectMapper,
                             com.datapulse.ai.core.services.DatasetDeletionService deletionService) {
        this.datasetRepository = datasetRepository;
        this.ingestionService = ingestionService;
        this.recommendationService = recommendationService;
        this.schemaRepositoryPort = schemaRepositoryPort;
        this.storagePort = storagePort;
        this.objectMapper = objectMapper != null ? objectMapper : new com.fasterxml.jackson.databind.ObjectMapper();
        this.deletionService = deletionService;
    }

    @PostMapping
    public ResponseEntity<DatasetResponse> createDataset(@Valid @RequestBody DatasetCreateRequest request) {
        AuthPrincipal user = SecurityUtils.currentUser();
        Dataset dataset = new Dataset(
            UUID.randomUUID(),
            request.workspaceId(),
            request.dataSourceId(),
            request.name(),
            request.description(),
            Instant.now(),
            Instant.now(),
            user.id(),
            user.organizationId()
        );
        
        Dataset saved = datasetRepository.save(dataset);
        return ResponseEntity.status(HttpStatus.CREATED).body(mapToResponse(saved));
    }

    @GetMapping
    public ResponseEntity<List<DatasetResponse>> listDatasets() {
        AuthPrincipal user = SecurityUtils.currentUser();
        List<Dataset> visibleDatasets = DatasetScope.visibleDatasets(datasetRepository, user);

        java.util.Map<UUID, com.datapulse.ai.core.domain.DatasetVersion> latestVersions =
                DatasetScope.visibleVersions(datasetRepository, user).stream()
                .collect(Collectors.toMap(
                        com.datapulse.ai.core.domain.DatasetVersion::datasetId,
                        v -> v,
                        (v1, v2) -> (v1.createdAt() != null && v2.createdAt() != null && v1.createdAt().isAfter(v2.createdAt())) ? v1 : v2
                ));

        List<DatasetResponse> responses = visibleDatasets.stream()
                .map(ds -> {
                    String status = latestVersions.containsKey(ds.id()) && latestVersions.get(ds.id()).status() != null
                            ? latestVersions.get(ds.id()).status().name()
                            : "READY";
                    return mapToResponse(ds, status);
                })
                .collect(Collectors.toList());
        return ResponseEntity.ok(responses);
    }

    @GetMapping("/{id}")
    public ResponseEntity<DatasetResponse> getDataset(@PathVariable("id") UUID id) {
        Dataset dataset = requireReadableDataset(id);
        List<com.datapulse.ai.core.domain.DatasetVersion> versions = datasetRepository.findVersionsByDatasetId(id);
        String status = (!versions.isEmpty() && versions.get(versions.size() - 1).status() != null)
                ? versions.get(versions.size() - 1).status().name()
                : "READY";
        return ResponseEntity.ok(mapToResponse(dataset, status));
    }

    @PatchMapping("/{id}")
    public ResponseEntity<DatasetResponse> updateDataset(@PathVariable("id") UUID id, @RequestBody DatasetUpdateRequest request) {
        Dataset existing = requireOwnedDataset(id);
            
        Dataset updated = new Dataset(
            existing.id(),
            existing.workspaceId(),
            existing.dataSourceId(),
            request.name() != null ? request.name() : existing.name(),
            request.description() != null ? request.description() : existing.description(),
            existing.createdAt(),
            Instant.now(),
            existing.ownerId(),
            existing.organizationId()
        );
        
        Dataset saved = datasetRepository.save(updated);
        return ResponseEntity.ok(mapToResponse(saved));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteDataset(@PathVariable("id") UUID id) {
        requireOwnedDataset(id);
        deletionService.deleteDataset(id);
        return ResponseEntity.noContent().build();
    }
    
    @PostMapping("/{id}/versions")
    @Transactional
    public ResponseEntity<com.datapulse.ai.shared.dto.DatasetVersionResponse> uploadDataset(
            @PathVariable("id") UUID id,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            @RequestHeader(value = "X-Processing-Mode", required = false) String processingModeHeader,
            @RequestHeader(value = "X-Correlation-ID", required = false) String headerCorrelationId,
            @RequestHeader(value = "X-Trace-ID", required = false) String headerTraceId) {
        
        requireOwnedDataset(id);

        String correlationId = HeaderValidationUtils.validateOrGenerateId(headerCorrelationId);
        String traceId = HeaderValidationUtils.validateOrGenerateId(headerTraceId);

        boolean asyncMode = "async".equalsIgnoreCase(processingModeHeader)
                || "async".equalsIgnoreCase(defaultProcessingMode);

        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file cannot be empty");
        }

        try {
            com.datapulse.ai.core.domain.DatasetVersion version = ingestionService.ingestFile(
                    id,
                    file.getOriginalFilename(),
                    file.getInputStream(),
                    file.getContentType(),
                    file.getSize(),
                    correlationId,
                    traceId,
                    asyncMode
            );

            com.datapulse.ai.shared.dto.DatasetVersionResponse response = mapToVersionResponse(version);

            return ResponseEntity.status(HttpStatus.CREATED)
                    .header("X-Correlation-ID", correlationId)
                    .header("X-Trace-ID", traceId)
                    .body(response);
        } catch (java.io.IOException e) {
            throw new RuntimeException("Failed to read upload stream", e);
        }
    }
    
    @GetMapping("/{id}/versions")
    public ResponseEntity<List<com.datapulse.ai.shared.dto.DatasetVersionResponse>> getDatasetVersions(@PathVariable("id") UUID id) {
        requireReadableDataset(id);
        List<com.datapulse.ai.shared.dto.DatasetVersionResponse> versions = datasetRepository.findVersionsByDatasetId(id).stream()
                .map(this::mapToVersionResponse)
                .collect(Collectors.toList());
        return ResponseEntity.ok(versions);
    }

    @GetMapping("/{id}/versions/{versionId}")
    public ResponseEntity<com.datapulse.ai.shared.dto.DatasetVersionResponse> getDatasetVersion(
            @PathVariable("id") UUID id,
            @PathVariable("versionId") UUID versionId) {
        com.datapulse.ai.core.domain.DatasetVersion version = requireVersionOwnership(id, versionId);
        return ResponseEntity.ok(mapToVersionResponse(version));
    }

    @GetMapping({"/{id}/schema", "/{id}/versions/{versionId}/schema"})
    public ResponseEntity<Object> getDatasetSchema(
            @PathVariable("id") UUID id,
            @PathVariable(value = "versionId", required = false) UUID versionId) {
        requireReadableDataset(id);
        if (versionId != null) {
            requireVersionOwnership(id, versionId);
            return schemaRepositoryPort.findByVersionId(versionId)
                    .<ResponseEntity<Object>>map(ResponseEntity::ok)
                    .orElseGet(() -> ResponseEntity.notFound().build());
        }
        List<com.datapulse.ai.core.domain.DatasetVersion> versions = datasetRepository.findVersionsByDatasetId(id);
        if (!versions.isEmpty()) {
            UUID latestVersionId = versions.get(versions.size() - 1).id();
            return schemaRepositoryPort.findByVersionId(latestVersionId)
                    .<ResponseEntity<Object>>map(ResponseEntity::ok)
                    .orElseGet(() -> ResponseEntity.notFound().build());
        }
        return ResponseEntity.ok(java.util.Map.of());
    }

    @GetMapping({"/{id}/versions/{versionId}/preview", "/{id}/preview"})
    public ResponseEntity<java.util.Map<String, Object>> getDatasetPreview(
            @PathVariable("id") UUID id,
            @PathVariable(value = "versionId", required = false) UUID versionId,
            @RequestParam(name = "limit", defaultValue = "10") int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 1000));
        requireReadableDataset(id);
        UUID targetVersionId = versionId;
        if (targetVersionId != null) {
            requireVersionOwnership(id, targetVersionId);
        } else {
            List<com.datapulse.ai.core.domain.DatasetVersion> versions = datasetRepository.findVersionsByDatasetId(id);
            if (!versions.isEmpty()) {
                targetVersionId = versions.get(versions.size() - 1).id();
            }
        }

        if (targetVersionId == null) {
            return ResponseEntity.ok(java.util.Map.of("columns", List.of(), "rows", List.of()));
        }

        java.util.Optional<com.datapulse.ai.core.domain.DatasetSchema> schemaOpt = schemaRepositoryPort.findByVersionId(targetVersionId);
        if (schemaOpt.isEmpty() || schemaOpt.get().columns() == null || schemaOpt.get().columns().isEmpty()) {
            return ResponseEntity.ok(java.util.Map.of("columns", List.of(), "rows", List.of()));
        }

        List<String> columnNames = schemaOpt.get().columns().stream()
                .map(com.datapulse.ai.core.domain.ColumnMetadata::name)
                .toList();

        List<java.util.Map<String, Object>> rows = new java.util.ArrayList<>();
        try {
            java.util.Optional<com.datapulse.ai.core.domain.DatasetVersion> verOpt = datasetRepository.findVersionById(targetVersionId);
            if (verOpt.isPresent() && verOpt.get().storageObject() != null) {
                com.datapulse.ai.core.domain.DatasetVersion ver = verOpt.get();
                String filename = ver.originalFilename() != null ? ver.originalFilename().toLowerCase() : "";
                try (InputStream is = storagePort.openStream(ver.storageObject())) {
                    if (filename.endsWith(".json")) {
                        try (com.fasterxml.jackson.core.JsonParser parser = objectMapper.getFactory().createParser(is)) {
                            com.fasterxml.jackson.core.JsonToken token = parser.nextToken();
                            if (token == com.fasterxml.jackson.core.JsonToken.START_ARRAY) {
                                while (parser.nextToken() == com.fasterxml.jackson.core.JsonToken.START_OBJECT && rows.size() < safeLimit) {
                                    com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(parser);
                                    java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
                                    for (String col : columnNames) {
                                        com.fasterxml.jackson.databind.JsonNode val = node.get(col);
                                        if (val == null || val.isNull()) {
                                            row.put(col, null);
                                        } else if (val.isTextual()) {
                                            row.put(col, val.asText());
                                        } else if (val.isNumber()) {
                                            row.put(col, val.numberValue());
                                        } else if (val.isBoolean()) {
                                            row.put(col, val.asBoolean());
                                        } else {
                                            row.put(col, val.toString());
                                        }
                                    }
                                    rows.add(row);
                                }
                            } else if (token == com.fasterxml.jackson.core.JsonToken.START_OBJECT) {
                                com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(parser);
                                java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
                                for (String col : columnNames) {
                                    com.fasterxml.jackson.databind.JsonNode val = node.get(col);
                                    if (val == null || val.isNull()) {
                                        row.put(col, null);
                                    } else if (val.isTextual()) {
                                        row.put(col, val.asText());
                                    } else if (val.isNumber()) {
                                        row.put(col, val.numberValue());
                                    } else if (val.isBoolean()) {
                                        row.put(col, val.asBoolean());
                                    } else {
                                        row.put(col, val.toString());
                                    }
                                }
                                rows.add(row);
                            }
                        }
                    } else {
                        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(is, java.nio.charset.StandardCharsets.UTF_8))) {
                            String header = reader.readLine(); // skip header
                            if (header != null) {
                                String line;
                                int count = 0;
                                while ((line = reader.readLine()) != null && count < safeLimit) {
                                    java.util.List<String> parts = com.datapulse.ai.core.services.DynamicSchemaInferenceService.parseCsvLine(line);
                                    java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
                                    for (int c = 0; c < columnNames.size(); c++) {
                                        String val = c < parts.size() ? parts.get(c) : "";
                                        row.put(columnNames.get(c), val);
                                    }
                                    rows.add(row);
                                    count++;
                                }
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}

        return ResponseEntity.ok(java.util.Map.of(
                "columns", columnNames,
                "rows", rows
        ));
    }

    @GetMapping("/{id}/quality")
    public ResponseEntity<Object> getDatasetQuality(@PathVariable("id") UUID id) {
        requireReadableDataset(id);
        List<com.datapulse.ai.core.domain.DatasetVersion> versions = datasetRepository.findVersionsByDatasetId(id);
        if (versions.isEmpty()) {
            return ResponseEntity.ok(java.util.Map.of("compliance", 100.0, "totalRules", 0, "violations", 0));
        }
        UUID latestVerId = versions.get(versions.size() - 1).id();
        List<com.datapulse.ai.core.domain.RuleRecommendation> recs = recommendationService.generateRecommendations(latestVerId);
        return ResponseEntity.ok(java.util.Map.of(
                "compliance", 100.0,
                "totalRules", recs.size(),
                "violations", 0,
                "rules", recs
        ));
    }

    // --- Ownership & existence validation helpers (Task 2.2) ---

    /**
     * Verifies that the dataset exists and is not soft-deleted.
     * @throws ResourceNotFoundException if the dataset does not exist
     */
    private Dataset requireDataset(UUID id) {
        return datasetRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Dataset not found: " + id));
    }

    /**
     * A dataset is readable by its owner, or by a COMPANY_ADMIN of the owning organization.
     */
    private Dataset requireReadableDataset(UUID id) {
        Dataset dataset = requireDataset(id);
        if (!DatasetAccessPolicy.canRead(SecurityUtils.currentUser(), dataset.ownerId(), dataset.organizationId())) {
            throw new ForbiddenException("You do not have access to this dataset");
        }
        return dataset;
    }

    /**
     * Mutations (upload, update, delete) are restricted to the dataset owner.
     */
    private Dataset requireOwnedDataset(UUID id) {
        Dataset dataset = requireDataset(id);
        if (!DatasetAccessPolicy.canDelete(SecurityUtils.currentUser(), dataset.ownerId())) {
            throw new ForbiddenException("Only the dataset owner can perform this action");
        }
        return dataset;
    }

    /**
     * Verifies that the dataset exists, the version exists, and the version
     * belongs to the specified dataset.
     * @throws ResourceNotFoundException if dataset, version, or ownership fails
     */
    private com.datapulse.ai.core.domain.DatasetVersion requireVersionOwnership(UUID datasetId, UUID versionId) {
        requireReadableDataset(datasetId);
        com.datapulse.ai.core.domain.DatasetVersion version = datasetRepository.findVersionById(versionId)
                .orElseThrow(() -> new ResourceNotFoundException("Dataset version not found: " + versionId));
        if (!version.datasetId().equals(datasetId)) {
            throw new ResourceNotFoundException(
                    "Dataset version " + versionId + " does not belong to dataset " + datasetId);
        }
        return version;
    }

    private DatasetResponse mapToResponse(Dataset dataset) {
        return mapToResponse(dataset, "READY");
    }

    private DatasetResponse mapToResponse(Dataset dataset, String status) {
        return new DatasetResponse(
            dataset.id(),
            dataset.workspaceId(),
            dataset.dataSourceId(),
            dataset.name(),
            dataset.description(),
            status != null ? status : "READY",
            dataset.createdAt(),
            dataset.updatedAt()
        );
    }

    private com.datapulse.ai.shared.dto.DatasetVersionResponse mapToVersionResponse(com.datapulse.ai.core.domain.DatasetVersion version) {
        return new com.datapulse.ai.shared.dto.DatasetVersionResponse(
            version.id(),
            version.datasetId(),
            version.semanticVersion(),
            version.originalFilename(),
            version.storageObject() != null ? version.storageObject().objectKey() : null,
            version.storageObject() != null ? version.storageObject().uri() : null,
            version.storageObject() != null ? version.storageObject().size() : null,
            version.storageObject() != null ? version.storageObject().checksum() : null,
            version.status() != null ? version.status().name() : "UPLOADED",
            version.rowCount(),
            version.schemaId(),
            version.createdAt()
        );
    }

    @GetMapping("/{id}/versions/{versionId}/recommendations")
    public ResponseEntity<java.util.List<com.datapulse.ai.shared.dto.RuleRecommendationResponse>> getRecommendations(
            @PathVariable("id") UUID id,
            @PathVariable("versionId") UUID versionId) {

        requireVersionOwnership(id, versionId);

        java.util.List<com.datapulse.ai.core.domain.RuleRecommendation> rules = recommendationService.generateRecommendations(versionId);

        java.util.List<com.datapulse.ai.shared.dto.RuleRecommendationResponse> response = rules.stream()
                .map(r -> new com.datapulse.ai.shared.dto.RuleRecommendationResponse(
                        r.id(),
                        r.rule().columnName(),
                        r.rule().ruleType(),
                        r.rule().parameters(),
                        r.explanation(),
                        r.confidenceScore(),
                        r.source().name(),
                        r.generatedAt()
                )).toList();

        return ResponseEntity.ok(response);
    }
    @GetMapping("/active-jobs")
    public ResponseEntity<java.util.Map<String, Long>> getActiveJobs() {
        long activeJobs = DatasetScope.visibleVersions(datasetRepository, SecurityUtils.currentUser()).stream()
                .filter(v -> v.status() == VersionStatus.UPLOADING
                        || v.status() == VersionStatus.VALIDATING
                        || v.status() == VersionStatus.PROCESSING)
                .count();

    return ResponseEntity.ok(
            java.util.Map.of("activeJobs", activeJobs)
    );
}
}
