package com.datapulse.ai.infrastructure.config;

import com.datapulse.ai.shared.event.DatasetVersionUploadedPayload;
import com.datapulse.ai.shared.event.EventEnvelope;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StringOrJsonSerializerTest {

    private KafkaProducerConfig.StringOrJsonSerializer serializer;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        serializer = new KafkaProducerConfig.StringOrJsonSerializer();
        Map<String, Object> configs = new HashMap<>();
        serializer.configure(configs, false);
        objectMapper = new ObjectMapper().findAndRegisterModules();
    }

    @AfterEach
    void tearDown() {
        serializer.close();
    }

    @Test
    @DisplayName("Pre-serialized JSON String is published as raw JSON bytes without double-encoding")
    void testSerialize_PreSerializedJsonString_NotDoubleEncoded() throws Exception {
        UUID versionId = UUID.randomUUID();
        String jsonInput = "{\"eventType\":\"DatasetVersionUploaded\",\"versionId\":\"" + versionId + "\"}";

        byte[] bytes = serializer.serialize("test-topic", jsonInput);
        assertNotNull(bytes);

        String resultString = new String(bytes, StandardCharsets.UTF_8);
        assertEquals(jsonInput, resultString, "Raw JSON string must be preserved without outer quotes or escaping");

        // Verify it parses directly into an ObjectNode with field access
        JsonNode rootNode = objectMapper.readTree(bytes);
        assertTrue(rootNode.isObject(), "Root should be a JSON Object, not a TextNode/string literal");
        assertEquals("DatasetVersionUploaded", rootNode.path("eventType").asText());
        assertEquals(versionId.toString(), rootNode.path("versionId").asText());
    }

    @Test
    @DisplayName("Ordinary Java object payload is serialized properly to JSON bytes")
    void testSerialize_JavaObjectPayload_SerializedToJson() throws Exception {
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();

        DatasetVersionUploadedPayload payload = new DatasetVersionUploadedPayload(
                datasetId, versionId, workspaceId, "datasets/data.csv", "sha256-hash"
        );
        EventEnvelope<DatasetVersionUploadedPayload> envelope = EventEnvelope.create(
                "DatasetVersionUploaded", "1.0", "corr-1", "trace-1", "data-pulse-api", payload
        );

        byte[] bytes = serializer.serialize("test-topic", envelope);
        assertNotNull(bytes);

        JsonNode rootNode = objectMapper.readTree(bytes);
        assertTrue(rootNode.isObject());
        assertEquals("DatasetVersionUploaded", rootNode.path("eventType").asText());
        assertEquals("corr-1", rootNode.path("correlationId").asText());
        assertEquals("trace-1", rootNode.path("traceId").asText());
        assertEquals(datasetId.toString(), rootNode.path("payload").path("datasetId").asText());
        assertEquals(versionId.toString(), rootNode.path("payload").path("versionId").asText());
    }

    @Test
    @DisplayName("Null payload serializes to null")
    void testSerialize_NullPayload_ReturnsNull() {
        byte[] bytes = serializer.serialize("test-topic", null);
        assertNull(bytes);
    }

    @Test
    @DisplayName("Raw byte[] payload is passed through without modification")
    void testSerialize_ByteArray_Passthrough() {
        byte[] expected = new byte[]{1, 2, 3, 4, 5};
        byte[] actual = serializer.serialize("test-topic", expected);
        assertArrayEquals(expected, actual);
    }
}

