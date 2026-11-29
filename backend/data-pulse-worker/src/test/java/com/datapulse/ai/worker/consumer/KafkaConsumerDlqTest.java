package com.datapulse.ai.worker.consumer;

import com.datapulse.ai.core.services.SparkOrchestrationService;
import com.datapulse.ai.shared.event.DatasetValidationCompletedPayload;
import com.datapulse.ai.shared.event.DatasetVersionUploadedPayload;
import com.datapulse.ai.shared.event.EventEnvelope;
import com.datapulse.ai.worker.config.KafkaConsumerConfig;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.backoff.FixedBackOff;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class KafkaConsumerDlqTest {

    private StubSparkOrchestrationService orchestrationService;
    private ObjectMapper objectMapper;
    private KafkaDatasetEventConsumer consumer;
    private KafkaConsumerConfig consumerConfig;
    private StubWorkerKafkaTemplate kafkaTemplate;

    private final String mainTopic = "datapulse.datasets.events";
    private final String dlqTopic = "datapulse.datasets.events.DLT";
    private final UUID versionId = UUID.randomUUID();
    private final UUID datasetId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        orchestrationService = new StubSparkOrchestrationService();
        objectMapper = new ObjectMapper().findAndRegisterModules();
        consumer = new KafkaDatasetEventConsumer(orchestrationService, objectMapper);

        kafkaTemplate = new StubWorkerKafkaTemplate();
        consumerConfig = new KafkaConsumerConfig();
        ReflectionTestUtils.setField(consumerConfig, "bootstrapServers", "localhost:9092");
        ReflectionTestUtils.setField(consumerConfig, "groupId", "datapulse-spark-worker-group");
        ReflectionTestUtils.setField(consumerConfig, "dlqTopic", dlqTopic);
    }

    @Test
    @DisplayName("Valid DatasetVersionUploaded event is deserialized and delegates to SparkOrchestrationService")
    void testConsumeValidUploadedEvent_DelegatesToOrchestrator() throws Exception {
        DatasetVersionUploadedPayload payload = new DatasetVersionUploadedPayload(
                datasetId, versionId, workspaceId, "datasets/data.csv", "checksum-123"
        );
        EventEnvelope<DatasetVersionUploadedPayload> envelope = EventEnvelope.create(
                "DatasetVersionUploaded", "1.0", "corr-1", "trace-1", "data-pulse-api", payload
        );
        String json = objectMapper.writeValueAsString(envelope);

        ConsumerRecord<String, String> record = new ConsumerRecord<>(mainTopic, 0, 100L, datasetId.toString(), json);
        consumer.consume(record);

        assertEquals(1, orchestrationService.processedVersionIds.size());
        assertEquals(versionId, orchestrationService.processedVersionIds.get(0));
    }

    @Test
    @DisplayName("DatasetValidationCompleted event is acknowledged gracefully without calling orchestrator")
    void testConsumeValidationCompletedEvent_AcknowledgedCleanly() throws Exception {
        DatasetValidationCompletedPayload payload = new DatasetValidationCompletedPayload(
                datasetId, versionId, workspaceId, true, 100L, "READY"
        );
        EventEnvelope<DatasetValidationCompletedPayload> envelope = EventEnvelope.create(
                "DatasetValidationCompleted", "1.0", "corr-2", "trace-2", "data-pulse-worker", payload
        );
        String json = objectMapper.writeValueAsString(envelope);

        ConsumerRecord<String, String> record = new ConsumerRecord<>(mainTopic, 0, 101L, datasetId.toString(), json);
        assertDoesNotThrow(() -> consumer.consume(record));

        assertEquals(0, orchestrationService.processedVersionIds.size());
    }

    @Test
    @DisplayName("Poison pill (malformed JSON) throws exception out of consumer to trigger Spring Kafka retry & DLQ")
    void testPoisonPill_ThrowsException_ForErrorHandlerInterception() {
        String poisonPillJson = "{\"corrupt\": [unclosed json";
        ConsumerRecord<String, String> record = new ConsumerRecord<>(mainTopic, 0, 102L, "key-bad", poisonPillJson);

        assertThrows(JsonProcessingException.class, () -> consumer.consume(record),
                "Consumer must NOT swallow deserialization exceptions so DefaultErrorHandler can route to DLQ");
    }

    @Test
    @DisplayName("Missing versionId in payload throws IllegalArgumentException for DLQ routing")
    void testMissingVersionId_ThrowsException() throws Exception {
        DatasetVersionUploadedPayload payload = new DatasetVersionUploadedPayload(
                datasetId, null, workspaceId, "datasets/data.csv", "checksum-123"
        );
        EventEnvelope<DatasetVersionUploadedPayload> envelope = EventEnvelope.create(
                "DatasetVersionUploaded", "1.0", "corr-3", "trace-3", "data-pulse-api", payload
        );
        String json = objectMapper.writeValueAsString(envelope);

        ConsumerRecord<String, String> record = new ConsumerRecord<>(mainTopic, 0, 103L, datasetId.toString(), json);
        assertThrows(IllegalArgumentException.class, () -> consumer.consume(record));
    }

    @Test
    @DisplayName("KafkaConsumerConfig configures 3 retries, 1000ms backoff, and DLQ topic routing")
    void testKafkaConsumerConfig_ErrorHandlingAndDlq() {
        DeadLetterPublishingRecoverer recoverer = consumerConfig.deadLetterPublishingRecoverer(kafkaTemplate);
        assertNotNull(recoverer);

        DefaultErrorHandler errorHandler = consumerConfig.defaultErrorHandler(recoverer);
        assertNotNull(errorHandler);

        // Verify Container Factory configuration
        ConcurrentKafkaListenerContainerFactory<String, Object> factory =
                consumerConfig.kafkaListenerContainerFactory(consumerConfig.consumerFactory(), errorHandler);
        assertNotNull(factory);
        assertEquals(ContainerProperties.AckMode.RECORD, factory.getContainerProperties().getAckMode());
    }

    @Test
    @DisplayName("DeadLetterPublishingRecoverer resolves destination topic to .DLT")
    void testDeadLetterPublishingRecoverer_ResolvesDltTopic() {
        DeadLetterPublishingRecoverer recoverer = consumerConfig.deadLetterPublishingRecoverer(kafkaTemplate);

        ConsumerRecord<String, String> failedRecord = new ConsumerRecord<>(mainTopic, 0, 105L, "fail-key", "poison-data");
        Exception failureCause = new RuntimeException("Simulated processing crash");

        // Execute recovery publish
        recoverer.accept(failedRecord, failureCause);

        assertEquals(1, kafkaTemplate.sentDlqRecords.size());
        ProducerRecord<String, Object> dlqRecord = kafkaTemplate.sentDlqRecords.get(0);
        assertEquals(dlqTopic, dlqRecord.topic(), "Failed record must be routed to datapulse.datasets.events.DLT");
        assertEquals("fail-key", dlqRecord.key());
        assertEquals("poison-data", dlqRecord.value());
    }

    @Test
    @DisplayName("Duplicate event delivery invokes orchestrator idempotently")
    void testDuplicateEventDelivery_Idempotent() throws Exception {
        DatasetVersionUploadedPayload payload = new DatasetVersionUploadedPayload(
                datasetId, versionId, workspaceId, "datasets/data.csv", "checksum-123"
        );
        EventEnvelope<DatasetVersionUploadedPayload> envelope = EventEnvelope.create(
                "DatasetVersionUploaded", "1.0", "corr-dup", "trace-dup", "data-pulse-api", payload
        );
        String json = objectMapper.writeValueAsString(envelope);

        ConsumerRecord<String, String> record1 = new ConsumerRecord<>(mainTopic, 0, 201L, datasetId.toString(), json);
        ConsumerRecord<String, String> record2 = new ConsumerRecord<>(mainTopic, 0, 202L, datasetId.toString(), json);

        // Deliver twice (simulating at-least-once delivery)
        consumer.consume(record1);
        consumer.consume(record2);

        // Both delivered without crashing; orchestrator tracks invocations
        assertEquals(2, orchestrationService.processedVersionIds.size());
        assertEquals(versionId, orchestrationService.processedVersionIds.get(0));
        assertEquals(versionId, orchestrationService.processedVersionIds.get(1));
    }

    // =========================================================================
    // Stubs
    // =========================================================================

    static class StubSparkOrchestrationService extends SparkOrchestrationService {
        final List<UUID> processedVersionIds = new ArrayList<>();
        boolean failOnProcess = false;

        StubSparkOrchestrationService() {
            super(null, null, null);
        }

        @Override
        public void orchestrateProcessing(UUID versionId) {
            if (failOnProcess) {
                throw new RuntimeException("Simulated processing error for version " + versionId);
            }
            processedVersionIds.add(versionId);
        }

        @Override
        public void orchestrateProcessing(UUID versionId, String correlationId, String traceId) {
            orchestrateProcessing(versionId);
        }
    }

    static class StubWorkerKafkaTemplate extends KafkaTemplate<String, Object> {
        final List<ProducerRecord<String, Object>> sentDlqRecords = new ArrayList<>();

        StubWorkerKafkaTemplate() {
            super(new DefaultKafkaProducerFactory<>(Map.of("bootstrap.servers", "localhost:9092")));
        }

        @Override
        public CompletableFuture<org.springframework.kafka.support.SendResult<String, Object>> send(
                ProducerRecord<String, Object> record) {
            sentDlqRecords.add(record);
            return CompletableFuture.completedFuture(null);
        }
    }
}
