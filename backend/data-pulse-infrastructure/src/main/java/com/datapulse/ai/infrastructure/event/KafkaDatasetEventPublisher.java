package com.datapulse.ai.infrastructure.event;

import com.datapulse.ai.core.domain.Dataset;
import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.ports.DatasetEventPublisher;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.infrastructure.entity.OutboxEventEntity;
import com.datapulse.ai.infrastructure.entity.OutboxStatus;
import com.datapulse.ai.infrastructure.repository.SpringDataOutboxEventRepository;
import com.datapulse.ai.shared.event.DatasetValidationCompletedPayload;
import com.datapulse.ai.shared.event.DatasetVersionUploadedPayload;
import com.datapulse.ai.shared.event.EventEnvelope;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.UUID;

@Component
public class KafkaDatasetEventPublisher implements DatasetEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaDatasetEventPublisher.class);

    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final String datasetEventsTopic;
    private final DatasetRepository datasetRepository;
    private final SpringDataOutboxEventRepository outboxRepository;
    private final ObjectMapper objectMapper;

    @Autowired
    public KafkaDatasetEventPublisher(KafkaTemplate<String, Object> kafkaTemplate,
                                      @Value("${datapulse.kafka.topics.dataset-events:datapulse.datasets.events}") String datasetEventsTopic,
                                      @Autowired(required = false) DatasetRepository datasetRepository,
                                      SpringDataOutboxEventRepository outboxRepository,
                                      @Autowired(required = false) ObjectMapper objectMapper) {
        this.kafkaTemplate = java.util.Objects.requireNonNull(kafkaTemplate, "kafkaTemplate must not be null");
        this.datasetEventsTopic = datasetEventsTopic;
        this.datasetRepository = datasetRepository;
        this.outboxRepository = java.util.Objects.requireNonNull(outboxRepository, "outboxRepository must not be null - durable outbox persistence is mandatory");
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper().findAndRegisterModules();
    }

    public KafkaDatasetEventPublisher(KafkaTemplate<String, Object> kafkaTemplate,
                                      String datasetEventsTopic,
                                      SpringDataOutboxEventRepository outboxRepository) {
        this(kafkaTemplate, datasetEventsTopic, null, outboxRepository, null);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void publishVersionCreatedEvent(DatasetVersion version, String correlationId, String traceId) {
        UUID workspaceId = resolveWorkspaceId(version.datasetId());

        DatasetVersionUploadedPayload payload = new DatasetVersionUploadedPayload(
                version.datasetId(),
                version.id(),
                workspaceId,
                version.storageObject().objectKey(),
                version.storageObject().checksum()
        );

        EventEnvelope<DatasetVersionUploadedPayload> event = EventEnvelope.create(
                "DatasetVersionUploaded",
                "1.0",
                correlationId,
                traceId,
                "data-pulse-api",
                payload
        );

        publishWithOutbox(event, version.id(), version.datasetId().toString());
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void publishValidationCompletedEvent(DatasetVersion version, boolean passed, String correlationId, String traceId) {
        UUID workspaceId = resolveWorkspaceId(version.datasetId());

        DatasetValidationCompletedPayload payload = new DatasetValidationCompletedPayload(
                version.datasetId(),
                version.id(),
                workspaceId,
                passed,
                version.rowCount() != null ? version.rowCount() : 0L,
                version.status() != null ? version.status().name() : "UNKNOWN"
        );

        EventEnvelope<DatasetValidationCompletedPayload> event = EventEnvelope.create(
                "DatasetValidationCompleted",
                "1.0",
                correlationId,
                traceId,
                "data-pulse-worker",
                payload
        );

        publishWithOutbox(event, version.id(), version.datasetId().toString());
    }

    private <T> void publishWithOutbox(EventEnvelope<T> event, UUID aggregateId, String partitionKey) {
        // 1. Serialize to JSON. Fails fast with EventSerializationException if non-serializable.
        // Never falls back to toString(), preventing corrupt outbox payloads.
        String jsonPayload = serializeEvent(event);

        OutboxEventEntity outboxRecord = new OutboxEventEntity(
                event.eventId(),
                "DATASET_VERSION",
                aggregateId,
                event.eventType(),
                datasetEventsTopic,
                partitionKey,
                jsonPayload,
                OutboxStatus.PENDING
        );
        // Mandatory outbox persistence in the active database transaction.
        // Any DB failure propagates immediately so the outer transaction rolls back atomically.
        outboxRecord = outboxRepository.save(outboxRecord);
        final UUID outboxId = outboxRecord.getId();

        // 2. Transaction separation: do not hold DB transaction open during Kafka network dispatch.
        // If an active transaction exists, register afterCommit synchronization hook.
        // Otherwise (non-transactional caller or standalone unit tests), dispatch immediately.
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatchToKafka(outboxId, partitionKey, jsonPayload, event.eventId());
                }
            });
        } else {
            dispatchToKafka(outboxId, partitionKey, jsonPayload, event.eventId());
        }
    }

    private void dispatchToKafka(UUID outboxId, String partitionKey, String jsonPayload, UUID eventId) {
        if (kafkaTemplate == null) {
            return;
        }

        try {
            long startTime = System.currentTimeMillis();
            kafkaTemplate.send(datasetEventsTopic, partitionKey, jsonPayload)
                    .whenComplete((result, ex) -> {
                        long duration = System.currentTimeMillis() - startTime;
                        if (ex == null) {
                            outboxRepository.updateStatus(outboxId, OutboxStatus.PUBLISHED, null, Instant.now());
                            log.info("Successfully published event {} to topic {} partition {} [duration={}ms]",
                                    eventId, datasetEventsTopic,
                                    result != null && result.getRecordMetadata() != null ? result.getRecordMetadata().partition() : -1,
                                    duration);
                        } else {
                            outboxRepository.recordAttemptFailure(outboxId, OutboxStatus.PENDING, ex.getMessage(), Instant.now());
                            log.warn("Failed async Kafka send for event {}; safely retained in outbox as PENDING: {}",
                                    eventId, ex.getMessage());
                        }
                    });
        } catch (Exception ex) {
            outboxRepository.recordAttemptFailure(outboxId, OutboxStatus.PENDING, ex.getMessage(), Instant.now());
            log.warn("Kafka broker unavailable; event {} safely retained in outbox as PENDING: {}",
                    eventId, ex.getMessage());
        }
    }

    private UUID resolveWorkspaceId(UUID datasetId) {
        if (datasetRepository != null && datasetId != null) {
            try {
                return datasetRepository.findById(datasetId)
                        .map(Dataset::workspaceId)
                        .orElse(null);
            } catch (Exception e) {
                log.debug("Could not resolve workspaceId for datasetId {}: {}", datasetId, e.getMessage());
            }
        }
        return null;
    }

    private <T> String serializeEvent(EventEnvelope<T> event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (Exception e) {
            log.error("Failed to serialize event {} (type={}): {}", event.eventId(), event.eventType(), e.getMessage(), e);
            throw new EventSerializationException("Failed to serialize event " + event.eventId() + " to JSON", e);
        }
    }
}
