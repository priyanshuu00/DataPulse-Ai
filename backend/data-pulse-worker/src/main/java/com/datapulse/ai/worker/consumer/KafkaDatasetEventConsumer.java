package com.datapulse.ai.worker.consumer;

import com.datapulse.ai.core.services.SparkOrchestrationService;
import com.datapulse.ai.shared.event.DatasetValidationCompletedPayload;
import com.datapulse.ai.shared.event.DatasetVersionUploadedPayload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class KafkaDatasetEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(KafkaDatasetEventConsumer.class);

    private final SparkOrchestrationService orchestrationService;
    private final ObjectMapper objectMapper;

    public KafkaDatasetEventConsumer(SparkOrchestrationService orchestrationService, ObjectMapper objectMapper) {
        this.orchestrationService = orchestrationService;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(
            topics = "${datapulse.kafka.topics.dataset-events}",
            groupId = "${spring.kafka.consumer.group-id}",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void consume(ConsumerRecord<String, String> record) throws Exception {
        log.debug("Consuming record from topic {} partition {} offset {}", record.topic(), record.partition(), record.offset());

        // Parse root JSON node. Strip any UTF-8 BOM if present. Malformed JSON throws JsonProcessingException -> retried & routed to DLQ.
        String raw = record.value();
        if (raw != null) {
            if (raw.startsWith("\uFEFF")) {
                raw = raw.substring(1);
            }
            raw = raw.trim();
        }
        JsonNode rootNode = objectMapper.readTree(raw);
        if (rootNode == null || rootNode.isNull()) {
            throw new IllegalArgumentException("Received empty/null event record on topic " + record.topic());
        }

        String eventType = rootNode.path("eventType").asText("");
        String eventIdStr = rootNode.path("eventId").asText("");
        String correlationId = rootNode.path("correlationId").asText("");
        String traceId = rootNode.path("traceId").asText("");

        log.info("Received event {} (type={}) [traceId={}, correlationId={}]",
                eventIdStr, eventType, traceId, correlationId);

        if ("DatasetVersionUploaded".equals(eventType)) {
            JsonNode payloadNode = rootNode.path("payload");
            DatasetVersionUploadedPayload payload = objectMapper.treeToValue(payloadNode, DatasetVersionUploadedPayload.class);
            if (payload == null || payload.versionId() == null) {
                throw new IllegalArgumentException("Invalid payload: versionId is missing in event " + eventIdStr);
            }
            orchestrationService.orchestrateProcessing(payload.versionId(), correlationId, traceId);
        } else if ("DatasetValidationCompleted".equals(eventType)) {
            JsonNode payloadNode = rootNode.path("payload");
            DatasetValidationCompletedPayload payload = objectMapper.treeToValue(payloadNode, DatasetValidationCompletedPayload.class);
            log.info("Validation completed event received for eventId {} (versionId={}, passed={})",
                    eventIdStr, payload != null ? payload.versionId() : "unknown", payload != null && payload.passed());
        } else {
            log.warn("Ignored unrecognized event type: {} for eventId {}", eventType, eventIdStr);
        }
    }
}
