package com.datapulse.ai.core.services;

import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.ProcessingResult;
import com.datapulse.ai.core.domain.VersionStatus;
import com.datapulse.ai.core.ports.DataProcessorPort;
import com.datapulse.ai.core.ports.DatasetEventPublisher;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;

public class SparkOrchestrationService {

    private static final Logger log = LoggerFactory.getLogger(SparkOrchestrationService.class);

    private final DataProcessorPort dataProcessorPort;
    private final DatasetRepository datasetRepository;
    private final DatasetSchemaRepositoryPort schemaRepository;
    private final DatasetEventPublisher eventPublisher;

    public SparkOrchestrationService(DataProcessorPort dataProcessorPort,
                                     DatasetRepository datasetRepository,
                                     DatasetSchemaRepositoryPort schemaRepository) {
        this(dataProcessorPort, datasetRepository, schemaRepository, null);
    }

    public SparkOrchestrationService(DataProcessorPort dataProcessorPort,
                                     DatasetRepository datasetRepository,
                                     DatasetSchemaRepositoryPort schemaRepository,
                                     DatasetEventPublisher eventPublisher) {
        this.dataProcessorPort = dataProcessorPort;
        this.datasetRepository = datasetRepository;
        this.schemaRepository = schemaRepository;
        this.eventPublisher = eventPublisher;
    }

    public void orchestrateProcessing(UUID versionId) {
        orchestrateProcessing(versionId, null, null);
    }

    public void orchestrateProcessing(UUID versionId, String correlationId, String traceId) {
        DatasetVersion version = datasetRepository.findVersionById(versionId)
                .orElseThrow(() -> new IllegalArgumentException("Version not found: " + versionId));

        if (version.status() == VersionStatus.READY) {
            log.info("Dataset version {} is already READY. Skipping processing (idempotent no-op).", versionId);
            return;
        }

        if (version.status() == VersionStatus.FAILED) {
            log.warn("Dataset version {} is in FAILED status.", versionId);
            throw new IllegalStateException("Dataset version " + versionId + " is in FAILED state");
        }

        // 1. Atomic CAS claim: UPLOADED -> VALIDATING
        boolean claimed = datasetRepository.updateVersionStatusConditionally(
                versionId, VersionStatus.VALIDATING, VersionStatus.UPLOADED);
        if (!claimed) {
            log.info("Dataset version {} could not be claimed from UPLOADED (current status={}), skipping.",
                    versionId, version.status());
            return;
        }

        // 2. Atomic CAS transition: VALIDATING -> PROCESSING
        boolean inProcessing = datasetRepository.updateVersionStatusConditionally(
                versionId, VersionStatus.PROCESSING, VersionStatus.VALIDATING);
        if (!inProcessing) {
            log.warn("Dataset version {} failed to transition from VALIDATING to PROCESSING", versionId);
            return;
        }

        try {
            // 3. Invoke data processing
            ProcessingResult result = dataProcessorPort.processDataset(
                    version.datasetId(),
                    version.id(),
                    version.storageObject()
            );

            // 4. Save inferred schema if present
            UUID schemaId = null;
            if (result != null && result.schema() != null) {
                schemaRepository.save(result.schema());
                schemaId = result.schema().id();
            }

            // 5. Complete processing atomically: PROCESSING -> READY
            Long rowCount = result != null ? result.rowCount() : null;
            boolean completed = datasetRepository.completeVersionProcessing(
                    versionId,
                    VersionStatus.READY,
                    VersionStatus.PROCESSING,
                    schemaId,
                    rowCount
            );

            if (completed) {
                log.info("Dataset version {} successfully processed. Status=READY, rows={}, schemaId={}",
                        versionId, rowCount, schemaId);

                // 6. Publish validation completed event if publisher configured
                if (eventPublisher != null) {
                    DatasetVersion readyVersion = datasetRepository.findVersionById(versionId)
                            .orElse(version);
                    eventPublisher.publishValidationCompletedEvent(readyVersion, true, correlationId, traceId);
                }
            } else {
                log.warn("Dataset version {} could not complete transition to READY (status changed concurrently)", versionId);
            }

        } catch (Exception e) {
            log.error("Error processing dataset version {}: {}", versionId, e.getMessage(), e);
            datasetRepository.updateVersionStatusConditionally(
                    versionId, VersionStatus.FAILED, VersionStatus.PROCESSING);
            throw new RuntimeException("Failed to process dataset version: " + versionId, e);
        }
    }
}
