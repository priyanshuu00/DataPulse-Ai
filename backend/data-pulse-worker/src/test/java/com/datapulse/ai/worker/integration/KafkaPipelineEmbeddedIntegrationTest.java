package com.datapulse.ai.worker.integration;

import com.datapulse.ai.core.domain.*;
import com.datapulse.ai.core.ports.DataProcessorPort;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort;
import com.datapulse.ai.core.services.SparkOrchestrationService;
import com.datapulse.ai.infrastructure.entity.OutboxEventEntity;
import com.datapulse.ai.infrastructure.entity.OutboxStatus;
import com.datapulse.ai.infrastructure.event.KafkaDatasetEventPublisher;
import com.datapulse.ai.infrastructure.repository.SpringDataDatasetRepository;
import com.datapulse.ai.infrastructure.repository.SpringDataOutboxEventRepository;
import com.datapulse.ai.worker.DataPulseWorkerApplication;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = {DataPulseWorkerApplication.class, KafkaPipelineEmbeddedIntegrationTest.TestConfig.class})
@EmbeddedKafka(
        partitions = 1,
        topics = {"datapulse.datasets.events", "datapulse.datasets.events.DLT"},
        brokerProperties = {"listeners=PLAINTEXT://localhost:0", "port=0"}
)
@TestPropertySource(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class KafkaPipelineEmbeddedIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(KafkaPipelineEmbeddedIntegrationTest.class);

    private static final String MAIN_TOPIC = "datapulse.datasets.events";
    private static final String DLT_TOPIC = "datapulse.datasets.events.DLT";

    @Autowired
    private EmbeddedKafkaBroker embeddedKafkaBroker;

    @Autowired
    private KafkaDatasetEventPublisher publisher;

    @Autowired
    private SpringDataOutboxEventRepository outboxRepository;

    @Autowired
    private DatasetRepository datasetRepository;

    @Autowired
    private TrackingSparkOrchestrationService trackingOrchestrator;

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    private Consumer<String, String> dltConsumer;

    @BeforeEach
    void setUp() {
        trackingOrchestrator.reset();
        dltConsumer = createDltConsumer(embeddedKafkaBroker);
    }

    @AfterEach
    void tearDown() {
        if (dltConsumer != null) {
            try {
                dltConsumer.close();
            } catch (Exception ignored) {
            }
        }
    }

    private DatasetVersion createTestVersion(UUID datasetId, UUID versionId) {
        StorageObject storageObject = new StorageObject(
                "datapulse-raw",
                "datasets/" + datasetId + "/" + versionId + "/data.csv",
                "file:///tmp/data.csv",
                "etag-123",
                2048L,
                "text/csv",
                "a1b2c3d4e5f60718293a4b5c6d7e8f901234567890abcdef1234567890abcdef",
                StorageProvider.MINIO
        );
        return new DatasetVersion(
                versionId,
                datasetId,
                "1.0.0",
                null,
                "data.csv",
                storageObject,
                50L,
                VersionStatus.UPLOADED,
                "integration-test-user",
                Instant.now(),
                Instant.now()
        );
    }

    @Test
    @Order(1)
    @DisplayName("1-4. Publisher sends valid event to embedded broker -> Consumer deserializes, dispatches, and Outbox updates to PUBLISHED")
    void test1_ValidEvent_PublishedToBroker_ConsumedAndDispatched_OutboxMarkedPublished() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();

        // 1. Persist parent dataset so publisher resolves workspaceId
        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Integration Dataset", "Test Description", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        DatasetVersion version = createTestVersion(datasetId, versionId);

        CountDownLatch latch = new CountDownLatch(1);
        trackingOrchestrator.setExecutionLatch(latch);

        // 2. Publish event via transactional publisher
        publisher.publishVersionCreatedEvent(version, "corr-embed-1", "trace-embed-1");

        // 3. Await delivery through embedded Kafka broker to worker consumer
        boolean received = latch.await(10, TimeUnit.SECONDS);
        assertTrue(received, "Worker consumer should receive event from embedded Kafka broker within 10s");

        // Verify consumer dispatched to orchestrator with exact versionId
        assertTrue(trackingOrchestrator.getProcessedVersionIds().contains(versionId),
                "Orchestrator should have processed versionId " + versionId);

        // 4. Verify outbox record in DB transitioned to PUBLISHED after broker ack
        List<OutboxEventEntity> outboxList = outboxRepository.findByAggregateIdOrderByCreatedAtDesc(versionId);
        assertFalse(outboxList.isEmpty(), "Outbox record must exist in DB for versionId");
        OutboxEventEntity outboxRecord = outboxList.get(0);

        // Wait up to 5 seconds for async callback to update DB
        long deadline = System.currentTimeMillis() + 5000;
        while (outboxRecord.getStatus() != OutboxStatus.PUBLISHED && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
            outboxRecord = outboxRepository.findById(outboxRecord.getId()).orElse(outboxRecord);
        }

        assertEquals(OutboxStatus.PUBLISHED, outboxRecord.getStatus(),
                "Outbox status must be updated to PUBLISHED upon broker ack");
        assertTrue(outboxRecord.getPayload().contains(workspaceId.toString()),
                "Payload must contain non-null workspaceId");
    }

    @Test
    @Order(2)
    @DisplayName("5. Failed processing triggers 3 configured retries (total 4 attempts) on embedded broker")
    void test2_ProcessingFailure_TriggersConfiguredRetries() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();

        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Retry Dataset", "Test Description", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        DatasetVersion version = createTestVersion(datasetId, versionId);

        // Configure orchestrator to fail with an unrecoverable exception
        trackingOrchestrator.setThrowException(true);
        trackingOrchestrator.setExceptionMessage("Simulated pipeline processing crash");

        CountDownLatch retryLatch = new CountDownLatch(4); // 1 initial + 3 retries
        trackingOrchestrator.setAttemptLatch(retryLatch);

        publisher.publishVersionCreatedEvent(version, "corr-retry-test", "trace-retry-test");

        // Await 4 delivery attempts (with 250ms backoff interval, ~1.5s total)
        boolean completed = retryLatch.await(10, TimeUnit.SECONDS);
        assertTrue(completed, "Consumer should have retried 3 times (total 4 attempts) before exhausting");

        assertEquals(4, trackingOrchestrator.getInvocationCount(versionId),
                "Expected exactly 4 total processing attempts (1 initial + 3 retries)");
    }

    @Test
    @Order(3)
    @DisplayName("6. Poison-pill message (malformed JSON) routes to DLT topic after exhausted retries")
    void test3_PoisonPill_RoutesToDltWithDiagnostics() throws Exception {
        String poisonPill = "{\"corrupt\": [unclosed json";

        // Send corrupt payload directly to main topic and wait for broker ack
        kafkaTemplate.send(MAIN_TOPIC, "poison-key", poisonPill).get(5, TimeUnit.SECONDS);

        // Poll from DLT topic to verify message was forwarded to DLQ
        ConsumerRecord<String, String> record = null;
        long deadline = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < deadline && record == null) {
            ConsumerRecords<String, String> records = dltConsumer.poll(Duration.ofMillis(500));
            for (ConsumerRecord<String, String> rec : records) {
                if ("poison-key".equals(rec.key())) {
                    record = rec;
                    break;
                }
            }
        }

        assertNotNull(record, "DLT topic should receive poison-pill message within 15s");
        assertEquals(DLT_TOPIC, record.topic());
        assertEquals("poison-key", record.key());
        assertEquals(poisonPill, record.value());

        // Verify diagnostic exception headers are populated by DeadLetterPublishingRecoverer
        boolean hasExceptionHeader = false;
        for (Header header : record.headers()) {
            if (header.key().contains("exception-message")) {
                hasExceptionHeader = true;
                String exMsg = new String(header.value(), StandardCharsets.UTF_8);
                log.info("Verified DLT exception header: {}", exMsg);
                break;
            }
        }
        assertTrue(hasExceptionHeader, "DLT record must include exception diagnostic header");
    }

    @Test
    @Order(4)
    @DisplayName("7. Duplicate event delivery is handled safely without crashing")
    void test4_DuplicateEventDelivery_ToleratedSafely() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();

        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Duplicate Dataset", "Test", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        DatasetVersion version = createTestVersion(datasetId, versionId);

        CountDownLatch firstLatch = new CountDownLatch(1);
        trackingOrchestrator.setExecutionLatch(firstLatch);

        // 1. First delivery
        publisher.publishVersionCreatedEvent(version, "corr-dup-1", "trace-dup-1");
        assertTrue(firstLatch.await(10, TimeUnit.SECONDS), "First delivery should succeed");

        // 2. Duplicate delivery (e.g. at-least-once broker redelivery or crash recovery)
        CountDownLatch secondLatch = new CountDownLatch(1);
        trackingOrchestrator.setExecutionLatch(secondLatch);

        // Publish the same event again
        publisher.publishVersionCreatedEvent(version, "corr-dup-2", "trace-dup-2");
        boolean secondReceived = secondLatch.await(10, TimeUnit.SECONDS);
        assertTrue(secondReceived, "Second duplicate delivery should be consumed safely");

        // Verify that the consumer handled both events without throwing unhandled exceptions
        assertEquals(2, trackingOrchestrator.getInvocationCount(versionId),
                "Both deliveries should be processed through the consumer without crashing");
    }

    private Consumer<String, String> createDltConsumer(EmbeddedKafkaBroker broker) {
        Map<String, Object> props = KafkaTestUtils.consumerProps("dlt-test-group-" + UUID.randomUUID(), "true", broker);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);

        Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<String, String>(props).createConsumer();
        broker.consumeFromAnEmbeddedTopic(consumer, DLT_TOPIC);
        return consumer;
    }

    // =========================================================================
    // Test Configuration & Thread-Safe Stubs (Zero ByteBuddy / Zero Reflection)
    // =========================================================================

    @TestConfiguration
    static class TestConfig {

        @Bean
        @Primary
        public DataProcessorPort dataProcessorPort() {
            return (datasetId, versionId, storageObject) -> null;
        }

        @Bean
        @Primary
        public TrackingSparkOrchestrationService trackingSparkOrchestrationService(
                DatasetRepository datasetRepository,
                DatasetSchemaRepositoryPort schemaRepositoryPort) {
            return new TrackingSparkOrchestrationService(datasetRepository, schemaRepositoryPort);
        }
    }

    static class TrackingSparkOrchestrationService extends SparkOrchestrationService {
        private final List<UUID> processedVersionIds = new CopyOnWriteArrayList<>();
        private final Map<UUID, AtomicInteger> invocationCounts = new ConcurrentHashMap<>();
        private volatile boolean throwException = false;
        private volatile String exceptionMessage = "Simulated crash";
        private volatile CountDownLatch executionLatch = null;
        private volatile CountDownLatch attemptLatch = null;

        public TrackingSparkOrchestrationService(DatasetRepository datasetRepository,
                                                 DatasetSchemaRepositoryPort schemaRepository) {
            super(null, datasetRepository, schemaRepository);
        }

        public void reset() {
            processedVersionIds.clear();
            invocationCounts.clear();
            throwException = false;
            executionLatch = null;
            attemptLatch = null;
        }

        public void setThrowException(boolean throwException) { this.throwException = throwException; }
        public void setExceptionMessage(String exceptionMessage) { this.exceptionMessage = exceptionMessage; }
        public void setExecutionLatch(CountDownLatch latch) { this.executionLatch = latch; }
        public void setAttemptLatch(CountDownLatch latch) { this.attemptLatch = latch; }

        public List<UUID> getProcessedVersionIds() { return processedVersionIds; }
        public int getInvocationCount(UUID versionId) {
            AtomicInteger count = invocationCounts.get(versionId);
            return count != null ? count.get() : 0;
        }

        @Override
        public void orchestrateProcessing(UUID versionId) {
            invocationCounts.computeIfAbsent(versionId, k -> new AtomicInteger(0)).incrementAndGet();

            if (attemptLatch != null) {
                attemptLatch.countDown();
            }

            if (throwException) {
                throw new RuntimeException(exceptionMessage);
            }

            processedVersionIds.add(versionId);

            if (executionLatch != null) {
                executionLatch.countDown();
            }
        }

        @Override
        public void orchestrateProcessing(UUID versionId, String correlationId, String traceId) {
            orchestrateProcessing(versionId);
        }
    }
}
