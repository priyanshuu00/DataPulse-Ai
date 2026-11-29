package com.datapulse.ai.infrastructure.outbox;

import com.datapulse.ai.core.domain.*;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.infrastructure.entity.OutboxEventEntity;
import com.datapulse.ai.infrastructure.entity.OutboxStatus;
import com.datapulse.ai.infrastructure.event.EventSerializationException;
import com.datapulse.ai.infrastructure.event.KafkaDatasetEventPublisher;
import com.datapulse.ai.infrastructure.repository.SpringDataOutboxEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class OutboxEventPublishingTest {

    private StubKafkaTemplate kafkaTemplate;
    private StubDatasetRepository datasetRepository;
    private StubOutboxRepository outboxRepository;
    private SpringDataOutboxEventRepository outboxProxy;
    private ObjectMapper objectMapper;
    private com.datapulse.ai.infrastructure.event.KafkaDatasetEventPublisher publisher;
    private OutboxEventPoller poller;

    private final String topic = "datapulse.datasets.events";
    private final UUID workspaceId = UUID.randomUUID();
    private final UUID datasetId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        kafkaTemplate = new StubKafkaTemplate();
        datasetRepository = new StubDatasetRepository();
        outboxRepository = new StubOutboxRepository();
        outboxProxy = outboxRepository.createProxy();
        objectMapper = new ObjectMapper().findAndRegisterModules();

        publisher = new KafkaDatasetEventPublisher(kafkaTemplate, topic, datasetRepository, outboxProxy, objectMapper);
        poller = new OutboxEventPoller(outboxProxy, kafkaTemplate);
    }

    private DatasetVersion createTestVersion() {
        StorageObject storageObject = new StorageObject(
                "datapulse-raw",
                "datasets/" + workspaceId + "/" + datasetId + "/" + versionId + "/data.csv",
                "file:///tmp/data.csv",
                "etag-123",
                1024L,
                "text/csv",
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                StorageProvider.MINIO
        );
        return new DatasetVersion(
                versionId,
                datasetId,
                "1.0.0",
                null,
                "data.csv",
                storageObject,
                10L,
                VersionStatus.UPLOADED,
                "test-user",
                Instant.now(),
                Instant.now()
        );
    }

    @Test
    @DisplayName("publishVersionCreatedEvent resolves parent workspaceId and persists outbox record as PUBLISHED on successful Kafka send")
    void testPublishVersionCreatedEvent_ResolvesWorkspaceId_AndSavesOutbox() {
        DatasetVersion version = createTestVersion();
        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Test Dataset", "Desc", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        publisher.publishVersionCreatedEvent(version, "corr-123", "trace-456");

        // Verify outbox record exists
        assertEquals(1, outboxRepository.events.size());
        OutboxEventEntity saved = outboxRepository.events.values().iterator().next();

        assertNotNull(saved);
        assertEquals(OutboxStatus.PUBLISHED, saved.getStatus());
        assertEquals("DatasetVersionUploaded", saved.getEventType());
        assertEquals(versionId, saved.getAggregateId());
        assertTrue(saved.getPayload().contains(workspaceId.toString()), "Payload must contain non-null workspaceId");
        assertTrue(saved.getPayload().contains(versionId.toString()));
        assertTrue(saved.getPayload().contains("corr-123"));

        // Verify Kafka send occurred
        assertEquals(1, kafkaTemplate.sentRecords.size());
        assertEquals(topic, kafkaTemplate.sentRecords.get(0).topic());
        assertEquals(datasetId.toString(), kafkaTemplate.sentRecords.get(0).key());
    }

    @Test
    @DisplayName("Kafka broker outage retains outbox record in PENDING status (never marked PUBLISHED)")
    void testPublishVersionCreatedEvent_BrokerOutage_RetainsPending() {
        DatasetVersion version = createTestVersion();
        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Test Dataset", "Desc", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        // Configure stub to throw on immediate send (broker offline)
        kafkaTemplate.simulateImmediateFailure = true;
        kafkaTemplate.simulateFailureMessage = "Connection to node -1 could not be established. Broker may not be available.";

        assertDoesNotThrow(() -> publisher.publishVersionCreatedEvent(version, "corr-outage", "trace-outage"));

        assertEquals(1, outboxRepository.events.size());
        OutboxEventEntity saved = outboxRepository.events.values().iterator().next();

        // Must remain PENDING with failure info recorded
        assertEquals(OutboxStatus.PENDING, saved.getStatus());
        assertEquals(1, saved.getRetryCount());
        assertNotNull(saved.getLastError());
        assertTrue(saved.getLastError().contains("Connection to node -1"));
        assertNotEquals(OutboxStatus.PUBLISHED, saved.getStatus());
    }

    @Test
    @DisplayName("Kafka async failure callback retains outbox record in PENDING status")
    void testPublishVersionCreatedEvent_AsyncFailureCallback_RetainsPending() {
        DatasetVersion version = createTestVersion();
        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Test Dataset", "Desc", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        // Configure stub to return failed future
        CompletableFuture<SendResult<String, Object>> failedFuture = new CompletableFuture<>();
        failedFuture.completeExceptionally(new RuntimeException("Kafka acknowledgment timeout"));
        kafkaTemplate.customFuture = failedFuture;

        assertDoesNotThrow(() -> publisher.publishVersionCreatedEvent(version, "corr-async-fail", "trace-async-fail"));

        assertEquals(1, outboxRepository.events.size());
        OutboxEventEntity saved = outboxRepository.events.values().iterator().next();

        // Must remain PENDING with retry recorded
        assertEquals(OutboxStatus.PENDING, saved.getStatus());
        assertEquals(1, saved.getRetryCount());
        assertTrue(saved.getLastError().contains("Kafka acknowledgment timeout"));
    }

    @Test
    @DisplayName("publishValidationCompletedEvent persists valid envelope with passed=true and rowCount")
    void testPublishValidationCompletedEvent_PersistsPayload() {
        DatasetVersion version = createTestVersion();
        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Test Dataset", "Desc", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        publisher.publishValidationCompletedEvent(version, true, "corr-val", "trace-val");

        assertEquals(1, outboxRepository.events.size());
        OutboxEventEntity saved = outboxRepository.events.values().iterator().next();

        assertEquals("DatasetValidationCompleted", saved.getEventType());
        assertEquals(OutboxStatus.PUBLISHED, saved.getStatus());
        assertTrue(saved.getPayload().contains("\"passed\":true"));
        assertTrue(saved.getPayload().contains(workspaceId.toString()));
        assertTrue(saved.getPayload().contains("\"rowCount\":10"));
    }

    @Test
    @DisplayName("Serialization failure throws EventSerializationException and never creates an outbox record")
    void testPublishVersionCreatedEvent_SerializationFailure_ThrowsExceptionAndDoesNotPersistOutbox() {
        ObjectMapper failingMapper = new ObjectMapper() {
            @Override
            public String writeValueAsString(Object value) throws com.fasterxml.jackson.core.JsonProcessingException {
                throw new com.fasterxml.jackson.core.JsonParseException(null, "Simulated serialization crash");
            }
        };

        KafkaDatasetEventPublisher failingPublisher = new KafkaDatasetEventPublisher(
                kafkaTemplate, topic, datasetRepository, outboxProxy, failingMapper);

        DatasetVersion version = createTestVersion();
        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Test Dataset", "Desc", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        assertThrows(EventSerializationException.class,
                () -> failingPublisher.publishVersionCreatedEvent(version, "corr-fail", "trace-fail"));

        // Crucial guarantee: Outbox table must NOT contain any corrupt or pending record
        assertEquals(0, outboxRepository.events.size(), "No outbox record should be persisted when serialization fails");
        assertEquals(0, kafkaTemplate.sentRecords.size(), "No Kafka dispatch should occur when serialization fails");
    }

    @Test
    @DisplayName("In an active transaction, Kafka dispatch is deferred until after transaction commit")
    void testPublishVersionCreatedEvent_TransactionalAfterCommit_DispatchesOnlyAfterCommit() {
        DatasetVersion version = createTestVersion();
        Dataset dataset = new Dataset(datasetId, workspaceId, UUID.randomUUID(), "Test Dataset", "Desc", Instant.now(), Instant.now());
        datasetRepository.save(dataset);

        // Simulate active Spring transaction synchronization
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            publisher.publishVersionCreatedEvent(version, "corr-tx", "trace-tx");

            // Outbox record exists in PENDING status within uncommitted transaction
            assertEquals(1, outboxRepository.events.size());
            OutboxEventEntity saved = outboxRepository.events.values().iterator().next();
            assertEquals(OutboxStatus.PENDING, saved.getStatus());

            // Kafka dispatch must NOT have occurred yet!
            assertEquals(0, kafkaTemplate.sentRecords.size(), "Kafka send must not occur before transaction commit");

            // Simulate transaction commit triggering afterCommit hooks
            List<org.springframework.transaction.support.TransactionSynchronization> synchronizations =
                    org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations();
            for (org.springframework.transaction.support.TransactionSynchronization sync : synchronizations) {
                sync.afterCommit();
            }

            // Now Kafka send must have occurred!
            assertEquals(1, kafkaTemplate.sentRecords.size(), "Kafka send must occur after transaction commit");
            assertEquals(OutboxStatus.PUBLISHED, saved.getStatus());
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.setActualTransactionActive(false);
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("OutboxEventPoller claims pending events and dispatches to Kafka broker")
    void testOutboxEventPoller_DrainsPendingEvents() {
        OutboxEventEntity event = new OutboxEventEntity(
                UUID.randomUUID(),
                "DATASET_VERSION",
                versionId,
                "DatasetVersionUploaded",
                topic,
                datasetId.toString(),
                "{\"eventId\":\"" + UUID.randomUUID() + "\",\"eventType\":\"DatasetVersionUploaded\"}",
                OutboxStatus.PENDING
        );
        outboxRepository.events.put(event.getId(), event);

        int dispatched = poller.pollAndPublish();

        assertEquals(1, dispatched);
        OutboxEventEntity updated = outboxRepository.events.get(event.getId());
        assertEquals(OutboxStatus.PUBLISHED, updated.getStatus());
        assertEquals(1, kafkaTemplate.sentRecords.size());
        assertEquals(topic, kafkaTemplate.sentRecords.get(0).topic());
        assertEquals(datasetId.toString(), kafkaTemplate.sentRecords.get(0).key());
    }

    @Test
    @DisplayName("OutboxEventPoller reclaims stale IN_FLIGHT events when worker node crashed")
    void testOutboxEventPoller_ReclaimsStaleInFlight() {
        OutboxEventEntity stale = new OutboxEventEntity(
                UUID.randomUUID(),
                "DATASET_VERSION",
                versionId,
                "DatasetVersionUploaded",
                topic,
                datasetId.toString(),
                "{}",
                OutboxStatus.IN_FLIGHT
        );
        stale.setLastAttemptAt(Instant.now().minusSeconds(120));
        outboxRepository.events.put(stale.getId(), stale);

        // When Kafka is offline during reclaim cycle
        kafkaTemplate.simulateImmediateFailure = true;
        kafkaTemplate.simulateFailureMessage = "Broker offline during reclaim";

        poller.pollAndPublish();

        OutboxEventEntity reclaimed = outboxRepository.events.get(stale.getId());
        assertEquals(OutboxStatus.PENDING, reclaimed.getStatus());
    }

    @Test
    @DisplayName("Mandatory dependency: instantiating publisher without outboxRepository throws NullPointerException")
    void testConstructor_NullOutboxRepository_ThrowsNullPointerException() {
        NullPointerException ex = assertThrows(NullPointerException.class, () ->
                new KafkaDatasetEventPublisher(kafkaTemplate, topic, datasetRepository, null, objectMapper));
        assertTrue(ex.getMessage().contains("outboxRepository must not be null"));

        NullPointerException ex2 = assertThrows(NullPointerException.class, () ->
                new KafkaDatasetEventPublisher(kafkaTemplate, topic, null));
        assertTrue(ex2.getMessage().contains("outboxRepository must not be null"));
    }

    @Test
    @DisplayName("Application context startup fails if required SpringDataOutboxEventRepository bean is missing")
    void testContextStartup_MissingOutboxRepository_FailsStartup() {
        org.springframework.context.annotation.AnnotationConfigApplicationContext ctx =
                new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        ctx.registerBean("kafkaTemplate", org.springframework.kafka.core.KafkaTemplate.class, () -> kafkaTemplate);
        ctx.register(KafkaDatasetEventPublisher.class);

        assertThrows(org.springframework.beans.factory.UnsatisfiedDependencyException.class, ctx::refresh,
                "Context refresh must fail with UnsatisfiedDependencyException when outbox repository bean is missing");
        ctx.close();
    }

    // =========================================================================
    // Lightweight Test Doubles (Zero ByteBuddy / Zero Reflection Hanging)
    // =========================================================================

    record SentRecord(String topic, String key, Object data) {}

    static class StubKafkaTemplate extends KafkaTemplate<String, Object> {
        boolean simulateImmediateFailure = false;
        String simulateFailureMessage = "Broker offline";
        final List<SentRecord> sentRecords = new ArrayList<>();
        CompletableFuture<SendResult<String, Object>> customFuture = null;

        StubKafkaTemplate() {
            super(new DefaultKafkaProducerFactory<>(Map.of("bootstrap.servers", "localhost:9092")));
        }

        @Override
        public CompletableFuture<SendResult<String, Object>> send(String topic, String key, Object data) {
            if (simulateImmediateFailure) {
                throw new RuntimeException(simulateFailureMessage);
            }
            sentRecords.add(new SentRecord(topic, key, data));
            if (customFuture != null) {
                return customFuture;
            }
            SendResult<String, Object> result = new SendResult<>(
                    new ProducerRecord<>(topic, key, data),
                    new RecordMetadata(new TopicPartition(topic, 0), 0L, 0, Instant.now().toEpochMilli(), 0, 0)
            );
            return CompletableFuture.completedFuture(result);
        }
    }

    static class StubDatasetRepository implements DatasetRepository {
        final Map<UUID, Dataset> datasets = new HashMap<>();

        @Override
        public Dataset save(Dataset dataset) {
            datasets.put(dataset.id(), dataset);
            return dataset;
        }

        @Override
        public Optional<Dataset> findById(UUID id) {
            return Optional.ofNullable(datasets.get(id));
        }

        @Override
        public List<Dataset> findAll() { return new ArrayList<>(datasets.values()); }
        @Override
        public List<Dataset> findByWorkspaceId(UUID workspaceId) { return Collections.emptyList(); }
        @Override
        public void deleteById(UUID id) { datasets.remove(id); }
        @Override
        public DatasetVersion saveVersion(DatasetVersion version) { return version; }
        @Override
        public Optional<DatasetVersion> findVersionById(UUID versionId) { return Optional.empty(); }
        @Override
        public List<DatasetVersion> findVersionsByDatasetId(UUID datasetId) { return Collections.emptyList(); }
        @Override
        public long countVersionsByStatus(VersionStatus status) { return 0L; }
        @Override
        public List<DatasetVersion> findAllVersions() { return Collections.emptyList(); }
        @Override
        public long getTotalStorageBytes() { return 0L; }
    }

    static class StubOutboxRepository implements InvocationHandler {
        final Map<UUID, OutboxEventEntity> events = new LinkedHashMap<>();

        SpringDataOutboxEventRepository createProxy() {
            return (SpringDataOutboxEventRepository) Proxy.newProxyInstance(
                    SpringDataOutboxEventRepository.class.getClassLoader(),
                    new Class<?>[]{SpringDataOutboxEventRepository.class},
                    this
            );
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("save".equals(name)) {
                OutboxEventEntity entity = (OutboxEventEntity) args[0];
                events.put(entity.getId(), entity);
                return entity;
            } else if ("claimEvent".equals(name)) {
                UUID id = (UUID) args[0];
                OutboxStatus newStatus = (OutboxStatus) args[1];
                OutboxStatus expected = (OutboxStatus) args[2];
                Instant now = (Instant) args[3];
                OutboxEventEntity e = events.get(id);
                if (e != null && e.getStatus() == expected) {
                    e.setStatus(newStatus);
                    e.setLastAttemptAt(now);
                    e.setUpdatedAt(now);
                    return 1;
                }
                return 0;
            } else if ("updateStatus".equals(name)) {
                UUID id = (UUID) args[0];
                OutboxStatus status = (OutboxStatus) args[1];
                String error = (String) args[2];
                Instant now = (Instant) args[3];
                OutboxEventEntity e = events.get(id);
                if (e != null) {
                    e.setStatus(status);
                    e.setLastError(error);
                    e.setUpdatedAt(now);
                    return 1;
                }
                return 0;
            } else if ("recordAttemptFailure".equals(name)) {
                UUID id = (UUID) args[0];
                OutboxStatus status = (OutboxStatus) args[1];
                String error = (String) args[2];
                Instant now = (Instant) args[3];
                OutboxEventEntity e = events.get(id);
                if (e != null) {
                    e.setStatus(status);
                    e.setRetryCount(e.getRetryCount() + 1);
                    e.setLastError(error);
                    e.setLastAttemptAt(now);
                    e.setUpdatedAt(now);
                    return 1;
                }
                return 0;
            } else if ("findByStatusOrderByCreatedAtAsc".equals(name)) {
                OutboxStatus status = (OutboxStatus) args[0];
                List<OutboxEventEntity> list = new ArrayList<>();
                for (OutboxEventEntity e : events.values()) {
                    if (e.getStatus() == status) {
                        list.add(e);
                    }
                }
                return list;
            } else if ("findByStatusAndLastAttemptAtBefore".equals(name)) {
                OutboxStatus status = (OutboxStatus) args[0];
                Instant before = (Instant) args[1];
                List<OutboxEventEntity> list = new ArrayList<>();
                for (OutboxEventEntity e : events.values()) {
                    if (e.getStatus() == status && e.getLastAttemptAt() != null && e.getLastAttemptAt().isBefore(before)) {
                        list.add(e);
                    }
                }
                return list;
            }
            return null;
        }
    }
}
