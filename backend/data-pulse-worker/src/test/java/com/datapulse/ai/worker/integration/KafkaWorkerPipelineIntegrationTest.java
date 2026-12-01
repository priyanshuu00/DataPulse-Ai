package com.datapulse.ai.worker.integration;

import com.datapulse.ai.core.domain.*;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort;
import com.datapulse.ai.core.ports.ObjectStoragePort;
import com.datapulse.ai.infrastructure.entity.OutboxEventEntity;
import com.datapulse.ai.infrastructure.entity.OutboxStatus;
import com.datapulse.ai.infrastructure.event.KafkaDatasetEventPublisher;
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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = {DataPulseWorkerApplication.class, KafkaWorkerPipelineIntegrationTest.IntegrationTestConfig.class})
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
class KafkaWorkerPipelineIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(KafkaWorkerPipelineIntegrationTest.class);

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
    private DatasetSchemaRepositoryPort schemaRepositoryPort;

    @Autowired
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired
    private MemoryTestStoragePort memoryStorage;

    private Consumer<String, String> dltConsumer;

    @BeforeEach
    void setUp() {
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

    @Test
    @Order(1)
    @DisplayName("1. Full Pipeline: Upload event -> Worker streams CSV -> Infers schema -> Status reaches READY")
    void test1_FullWorkerProcessingPipeline_CsvDataset() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();

        // 1. Create parent dataset
        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Pipeline Test CSV", "Test", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        // 2. Put raw CSV into storage
        String csvData = "user_id,full_name,rating,active,joined_at\n" +
                "101,Alice Johnson,4.9,true,2026-01-15T10:00:00Z\n" +
                "102,Bob Smith,3.7,false,2026-02-20T14:30:00Z\n" +
                "103,Charlie Brown,4.5,true,2026-03-10T09:15:00Z\n";
        String objectKey = "datasets/" + datasetId + "/" + versionId + "/users.csv";
        memoryStorage.putFile(objectKey, csvData.getBytes(StandardCharsets.UTF_8));

        StorageObject storageObject = new StorageObject(
                "datapulse-raw",
                objectKey,
                "file:///" + objectKey,
                "etag-csv-1",
                (long) csvData.length(),
                "text/csv",
                "sha256-csv-1",
                StorageProvider.MINIO
        );

        DatasetVersion version = new DatasetVersion(
                versionId,
                datasetId,
                "1.0.0",
                null,
                "users.csv",
                storageObject,
                null,
                VersionStatus.UPLOADED,
                "pipeline-tester",
                Instant.now(),
                Instant.now()
        );
        datasetRepository.saveVersion(version);

        // 3. Publish ingestion event
        publisher.publishVersionCreatedEvent(version, "corr-pipeline-1", "trace-pipeline-1");

        // 4. Poll database until version transitions to READY (processed by worker consumer)
        DatasetVersion processed = null;
        long deadline = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < deadline) {
            Optional<DatasetVersion> verOpt = datasetRepository.findVersionById(versionId);
            if (verOpt.isPresent() && verOpt.get().status() == VersionStatus.READY) {
                processed = verOpt.get();
                break;
            }
            Thread.sleep(200);
        }

        assertNotNull(processed, "Worker should process version to READY within 15s");
        assertEquals(VersionStatus.READY, processed.status());
        assertEquals(3L, processed.rowCount(), "Row count should be inferred as 3");
        assertNotNull(processed.schemaId(), "Schema ID must be assigned");

        // 5. Verify persisted schema
        Optional<DatasetSchema> schemaOpt = schemaRepositoryPort.findByVersionId(versionId);
        assertTrue(schemaOpt.isPresent(), "Schema must be persisted in repository");
        DatasetSchema schema = schemaOpt.get();
        assertEquals(5, schema.columns().size(), "All 5 columns should be inferred");

        // Verify column types inferred by DynamicSchemaInferenceService in worker
        Map<String, String> colTypes = new HashMap<>();
        schema.columns().forEach(c -> colTypes.put(c.name(), c.dataType()));
        assertEquals("INTEGER", colTypes.get("user_id"));
        assertEquals("STRING", colTypes.get("full_name"));
        assertEquals("DOUBLE", colTypes.get("rating"));
        assertEquals("BOOLEAN", colTypes.get("active"));
        assertEquals("TIMESTAMP", colTypes.get("joined_at"));

        // 6. Verify outbox record transitioned to PUBLISHED
        List<OutboxEventEntity> outboxList = outboxRepository.findByAggregateIdOrderByCreatedAtDesc(versionId);
        assertFalse(outboxList.isEmpty());
        assertEquals(OutboxStatus.PUBLISHED, outboxList.get(0).getStatus());
    }

    @Test
    @Order(2)
    @DisplayName("2. Full Pipeline: Upload event -> Worker streams JSON -> Infers schema -> Status reaches READY")
    void test2_FullWorkerProcessingPipeline_JsonDataset() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();

        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Pipeline Test JSON", "Test", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        String jsonData = "[\n" +
                "  {\"device_id\": 1001, \"battery\": 98.5, \"online\": true},\n" +
                "  {\"device_id\": 1002, \"battery\": 72.0, \"online\": false}\n" +
                "]";
        String objectKey = "datasets/" + datasetId + "/" + versionId + "/devices.json";
        memoryStorage.putFile(objectKey, jsonData.getBytes(StandardCharsets.UTF_8));

        StorageObject storageObject = new StorageObject(
                "datapulse-raw",
                objectKey,
                "file:///" + objectKey,
                "etag-json-1",
                (long) jsonData.length(),
                "application/json",
                "sha256-json-1",
                StorageProvider.MINIO
        );

        DatasetVersion version = new DatasetVersion(
                versionId,
                datasetId,
                "1.0.0",
                null,
                "devices.json",
                storageObject,
                null,
                VersionStatus.UPLOADED,
                "pipeline-tester",
                Instant.now(),
                Instant.now()
        );
        datasetRepository.saveVersion(version);

        publisher.publishVersionCreatedEvent(version, "corr-pipeline-2", "trace-pipeline-2");

        DatasetVersion processed = null;
        long deadline = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < deadline) {
            Optional<DatasetVersion> verOpt = datasetRepository.findVersionById(versionId);
            if (verOpt.isPresent() && verOpt.get().status() == VersionStatus.READY) {
                processed = verOpt.get();
                break;
            }
            Thread.sleep(200);
        }

        assertNotNull(processed, "Worker should process JSON version to READY within 15s");
        assertEquals(VersionStatus.READY, processed.status());
        assertEquals(2L, processed.rowCount());
        assertNotNull(processed.schemaId());
    }

    @Test
    @Order(3)
    @DisplayName("3. Idempotency: Duplicate delivery of completed version is a safe no-op")
    void test3_DuplicateDelivery_SafeNoOp() throws Exception {
        UUID workspaceId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();

        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Duplicate Test", "Test", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        // Pre-create version already in READY state (e.g. sync upload)
        StorageObject storageObject = new StorageObject("raw", "key", "uri", "etag", 100L, "text/csv", "h", StorageProvider.MINIO);
        DatasetVersion readyVersion = new DatasetVersion(
                versionId, datasetId, "1.0.0", UUID.randomUUID(), "data.csv", storageObject, 50L,
                VersionStatus.READY, "user", Instant.now(), Instant.now()
        );
        datasetRepository.saveVersion(readyVersion);

        // Publish event for already READY version
        publisher.publishVersionCreatedEvent(readyVersion, "corr-dup-test", "trace-dup-test");

        // Give consumer 2 seconds to process
        Thread.sleep(2000);

        // Status must remain READY without modification
        DatasetVersion after = datasetRepository.findVersionById(versionId).orElseThrow();
        assertEquals(VersionStatus.READY, after.status());
        assertEquals(50L, after.rowCount());
    }

    @Test
    @Order(4)
    @DisplayName("4. DLQ Routing: Poison-pill corrupted JSON routes to DLT topic with error headers")
    void test4_PoisonPill_RoutesToDlt() throws Exception {
        String poisonPill = "{corrupted json not valid";
        kafkaTemplate.send(MAIN_TOPIC, "poison-pipeline-key", poisonPill).get(5, TimeUnit.SECONDS);

        ConsumerRecord<String, String> record = null;
        long deadline = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < deadline && record == null) {
            ConsumerRecords<String, String> records = dltConsumer.poll(Duration.ofMillis(500));
            for (ConsumerRecord<String, String> rec : records) {
                if ("poison-pipeline-key".equals(rec.key())) {
                    record = rec;
                    break;
                }
            }
        }

        assertNotNull(record, "Poison pill must be routed to .DLT topic");
        assertEquals(DLT_TOPIC, record.topic());
        assertEquals(poisonPill, record.value());

        boolean hasExceptionHeader = false;
        for (Header header : record.headers()) {
            if (header.key().contains("exception-message")) {
                hasExceptionHeader = true;
                break;
            }
        }
        assertTrue(hasExceptionHeader, "DLT record must include exception header");
    }

    private Consumer<String, String> createDltConsumer(EmbeddedKafkaBroker broker) {
        Map<String, Object> props = KafkaTestUtils.consumerProps("worker-pipeline-dlt-" + UUID.randomUUID(), "true", broker);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);

        Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<String, String>(props).createConsumer();
        broker.consumeFromAnEmbeddedTopic(consumer, DLT_TOPIC);
        return consumer;
    }

    // =========================================================================
    // Test Storage Stub for in-memory stream delivery
    // =========================================================================

    @TestConfiguration
    static class IntegrationTestConfig {

        @Bean
        @Primary
        public MemoryTestStoragePort memoryTestStoragePort() {
            return new MemoryTestStoragePort();
        }
    }

    static class MemoryTestStoragePort implements ObjectStoragePort {
        private final Map<String, byte[]> files = new ConcurrentHashMap<>();

        public void putFile(String key, byte[] content) {
            files.put(key, content);
        }

        @Override
        public StorageObject uploadFile(String bucket, String objectKey, InputStream stream, String contentType, long size) {
            try {
                byte[] data = stream.readAllBytes();
                files.put(objectKey, data);
                return new StorageObject(bucket, objectKey, "file:///" + objectKey, "etag", (long) data.length, contentType, "hash", StorageProvider.MINIO);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public InputStream openStream(StorageObject storageObject) {
            byte[] data = files.get(storageObject.objectKey());
            if (data == null) {
                return new ByteArrayInputStream(new byte[0]);
            }
            return new ByteArrayInputStream(data);
        }

        @Override
        public InputStream openStream(String bucket, String objectKey) {
            byte[] data = files.get(objectKey);
            if (data == null) {
                return new ByteArrayInputStream(new byte[0]);
            }
            return new ByteArrayInputStream(data);
        }

        @Override
        public void delete(StorageObject storageObject) {
            files.remove(storageObject.objectKey());
        }
    }
}
