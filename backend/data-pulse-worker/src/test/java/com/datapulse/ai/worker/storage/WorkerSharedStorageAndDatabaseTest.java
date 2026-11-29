package com.datapulse.ai.worker.storage;

import com.datapulse.ai.core.domain.*;
import com.datapulse.ai.core.ports.DataProcessorPort;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort;
import com.datapulse.ai.core.ports.ObjectStoragePort;
import com.datapulse.ai.core.services.DynamicSchemaInferenceService;
import com.datapulse.ai.infrastructure.adapter.MinioStorageAdapter;
import com.datapulse.ai.infrastructure.adapter.SparkDataProcessorAdapter;
import com.datapulse.ai.infrastructure.config.SharedStorageAndDatabaseInitializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class WorkerSharedStorageAndDatabaseTest {

    @TempDir
    Path tempDir;

    private Path storageDir;
    private ObjectStoragePort storagePort;
    private DataProcessorPort dataProcessor;
    private DynamicSchemaInferenceService schemaInferenceService;

    @BeforeEach
    void setUp() throws Exception {
        storageDir = tempDir.resolve("storage");
        Files.createDirectories(storageDir);
        System.setProperty("datapulse.storage.path", storageDir.toAbsolutePath().toString());

        storagePort = new MinioStorageAdapter(null, "http://localhost:9000");
        schemaInferenceService = new DynamicSchemaInferenceService();
        dataProcessor = new SparkDataProcessorAdapter(null, storagePort, schemaInferenceService);
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("datapulse.storage.path");
    }

    @Test
    @DisplayName("Shared H2 Database: Concurrent connections with AUTO_SERVER=TRUE succeed without locking errors")
    void testConcurrentH2Connections_WithAutoServer_Succeed() throws Exception {
        Path dbPath = tempDir.resolve("shared_db").resolve("datapulse_db");
        Files.createDirectories(dbPath.getParent());

        String url = "jdbc:h2:file:" + dbPath.toAbsolutePath().toString().replace("\\", "/") + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL;AUTO_SERVER=TRUE";

        // Connection 1 (representing API process)
        try (Connection conn1 = DriverManager.getConnection(url, "sa", "")) {
            assertNotNull(conn1);
            conn1.createStatement().execute("CREATE TABLE IF NOT EXISTS test_sync (id INT PRIMARY KEY, name VARCHAR(50))");
            conn1.createStatement().execute("INSERT INTO test_sync VALUES (1, 'api_dataset')");

            // Connection 2 (representing Worker process connecting simultaneously)
            try (Connection conn2 = DriverManager.getConnection(url, "sa", "")) {
                assertNotNull(conn2);
                var rs = conn2.createStatement().executeQuery("SELECT name FROM test_sync WHERE id = 1");
                assertTrue(rs.next(), "Worker connection must read rows written by API connection");
                assertEquals("api_dataset", rs.getString("name"));
            }
        }
    }

    @Test
    @DisplayName("Storage Resolution: Worker processes CSV dataset via ObjectStoragePort local fallback stream")
    void testWorkerProcessesCsvDataset_ViaLocalFallbackStream() throws Exception {
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String bucket = "datapulse-raw";
        String objectKey = "datasets/" + datasetId + "/" + versionId + "/users.csv";

        String csvData = "id,name,salary,is_active,created_at\n" +
                "1,Alice,85000.50,true,2026-01-01T10:00:00Z\n" +
                "2,Bob,92000.00,false,2026-01-02T11:00:00Z\n" +
                "3,Charlie,78000.25,true,2026-01-03T12:00:00Z\n";

        // Simulate API uploading file to local fallback storage
        StorageObject uploaded = storagePort.uploadFile(
                bucket,
                objectKey,
                new ByteArrayInputStream(csvData.getBytes(StandardCharsets.UTF_8)),
                "text/csv",
                csvData.getBytes(StandardCharsets.UTF_8).length
        );

        assertNotNull(uploaded);

        // Worker processes dataset using storageObject
        ProcessingResult result = dataProcessor.processDataset(datasetId, versionId, uploaded);

        assertNotNull(result);
        assertEquals(versionId, result.versionId());
        assertEquals(3L, result.rowCount());
        assertEquals(5L, result.columnCount());
        assertEquals("csv", result.inferredFormat());

        DatasetSchema schema = result.schema();
        assertNotNull(schema);
        assertEquals(5, schema.columns().size());

        assertTrue(schema.columns().stream().anyMatch(c -> c.name().equals("id") && c.dataType().equals("INTEGER")));
        assertTrue(schema.columns().stream().anyMatch(c -> c.name().equals("name") && c.dataType().equals("STRING")));
        assertTrue(schema.columns().stream().anyMatch(c -> c.name().equals("salary") && c.dataType().equals("DOUBLE")));
        assertTrue(schema.columns().stream().anyMatch(c -> c.name().equals("is_active") && c.dataType().equals("BOOLEAN")));
        assertTrue(schema.columns().stream().anyMatch(c -> c.name().equals("created_at") && c.dataType().equals("TIMESTAMP")));
    }

    @Test
    @DisplayName("Storage Resolution: Worker processes JSON dataset via ObjectStoragePort local fallback stream")
    void testWorkerProcessesJsonDataset_ViaLocalFallbackStream() throws Exception {
        UUID datasetId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        String bucket = "datapulse-raw";
        String objectKey = "datasets/" + datasetId + "/" + versionId + "/events.json";

        String jsonData = "[\n" +
                "  {\"eventId\": 101, \"eventType\": \"login\", \"duration\": 1.45, \"success\": true},\n" +
                "  {\"eventId\": 102, \"eventType\": \"query\", \"duration\": 4.12, \"success\": false}\n" +
                "]";

        StorageObject uploaded = storagePort.uploadFile(
                bucket,
                objectKey,
                new ByteArrayInputStream(jsonData.getBytes(StandardCharsets.UTF_8)),
                "application/json",
                jsonData.getBytes(StandardCharsets.UTF_8).length
        );

        assertNotNull(uploaded);

        // Worker processes JSON dataset
        ProcessingResult result = dataProcessor.processDataset(datasetId, versionId, uploaded);

        assertNotNull(result);
        assertEquals(versionId, result.versionId());
        assertEquals(2L, result.rowCount());
        assertEquals(4L, result.columnCount());
        assertEquals("json", result.inferredFormat());

        DatasetSchema schema = result.schema();
        assertNotNull(schema);
        assertEquals(4, schema.columns().size());

        assertTrue(schema.columns().stream().anyMatch(c -> c.name().equals("eventId") && c.dataType().equals("INTEGER")));
        assertTrue(schema.columns().stream().anyMatch(c -> c.name().equals("eventType") && c.dataType().equals("STRING")));
        assertTrue(schema.columns().stream().anyMatch(c -> c.name().equals("duration") && c.dataType().equals("DOUBLE")));
        assertTrue(schema.columns().stream().anyMatch(c -> c.name().equals("success") && c.dataType().equals("BOOLEAN")));
    }
}
