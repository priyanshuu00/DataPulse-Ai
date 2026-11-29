package com.datapulse.ai.core.services;

import com.datapulse.ai.core.domain.ColumnMetadata;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class DynamicSchemaInferenceServiceTest {

    private DynamicSchemaInferenceService service;

    @BeforeEach
    void setUp() {
        service = new DynamicSchemaInferenceService();
    }

    private ByteArrayInputStream toStream(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("CSV: infers INTEGER, DOUBLE, BOOLEAN, TIMESTAMP, and STRING correctly")
    void testCsvBasicTypesInference() throws IOException {
        String csv = "id,name,score,active,created_at\n" +
                "1,Alice,95.5,true,2026-03-31T10:00:00Z\n" +
                "2,Bob,88.0,false,2026-04-01T12:30:00Z\n";

        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferCsvSchema(toStream(csv));

        assertThat(result.getRowCount()).isEqualTo(2);
        List<ColumnMetadata> cols = result.getColumns();
        assertThat(cols).hasSize(5);

        Map<String, ColumnMetadata> map = cols.stream().collect(Collectors.toMap(ColumnMetadata::name, c -> c));

        assertThat(map.get("id").dataType()).isEqualTo("INTEGER");
        assertThat(map.get("id").isNullable()).isFalse();
        assertThat(map.get("id").nullCount()).isEqualTo(0L);

        assertThat(map.get("name").dataType()).isEqualTo("STRING");
        assertThat(map.get("name").isNullable()).isFalse();

        assertThat(map.get("score").dataType()).isEqualTo("DOUBLE");
        assertThat(map.get("score").isNullable()).isFalse();

        assertThat(map.get("active").dataType()).isEqualTo("BOOLEAN");
        assertThat(map.get("active").isNullable()).isFalse();

        assertThat(map.get("created_at").dataType()).isEqualTo("TIMESTAMP");
        assertThat(map.get("created_at").isNullable()).isFalse();
    }

    @Test
    @DisplayName("CSV: numeric widening promotes INTEGER + DOUBLE to DOUBLE")
    void testCsvNumericPromotion() throws IOException {
        String csv = "val\n" +
                "10\n" +
                "20.5\n" +
                "30\n";

        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferCsvSchema(toStream(csv));
        assertThat(result.getColumns()).hasSize(1);
        assertThat(result.getColumns().get(0).dataType()).isEqualTo("DOUBLE");
    }

    @Test
    @DisplayName("CSV: inconsistent types fallback safely to STRING")
    void testCsvInconsistentTypesFallback() throws IOException {
        String csv = "val\n" +
                "10\n" +
                "hello\n" +
                "true\n";

        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferCsvSchema(toStream(csv));
        assertThat(result.getColumns()).hasSize(1);
        assertThat(result.getColumns().get(0).dataType()).isEqualTo("STRING");
    }

    @Test
    @DisplayName("CSV: handles null, empty, and missing values with isNullable=true")
    void testCsvNullAndEmptyValues() throws IOException {
        String csv = "id,optional_val\n" +
                "1,\n" +
                "2,100\n" +
                "3,null\n";

        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferCsvSchema(toStream(csv));
        Map<String, ColumnMetadata> map = result.getColumns().stream().collect(Collectors.toMap(ColumnMetadata::name, c -> c));

        assertThat(map.get("id").isNullable()).isFalse();
        assertThat(map.get("id").nullCount()).isEqualTo(0L);

        assertThat(map.get("optional_val").isNullable()).isTrue();
        assertThat(map.get("optional_val").nullCount()).isEqualTo(2L);
        assertThat(map.get("optional_val").dataType()).isEqualTo("INTEGER");
    }

    @Test
    @DisplayName("CSV: column with all null values defaults to STRING with isNullable=true")
    void testCsvAllNullColumn() throws IOException {
        String csv = "id,all_null\n" +
                "1,\n" +
                "2,\n";

        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferCsvSchema(toStream(csv));
        Map<String, ColumnMetadata> map = result.getColumns().stream().collect(Collectors.toMap(ColumnMetadata::name, c -> c));

        assertThat(map.get("all_null").dataType()).isEqualTo("STRING");
        assertThat(map.get("all_null").isNullable()).isTrue();
        assertThat(map.get("all_null").nullCount()).isEqualTo(2L);
    }

    @Test
    @DisplayName("CSV: correctly parses RFC-4180 quotes containing commas")
    void testCsvRFC4180Quotes() throws IOException {
        String csv = "id,full_name,amount\n" +
                "1,\"Doe, John\",1234.56\n" +
                "2,\"Smith, Jane\",7890.12\n";

        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferCsvSchema(toStream(csv));
        Map<String, ColumnMetadata> map = result.getColumns().stream().collect(Collectors.toMap(ColumnMetadata::name, c -> c));

        assertThat(map.get("full_name").dataType()).isEqualTo("STRING");
        assertThat(map.get("amount").dataType()).isEqualTo("DOUBLE");
        assertThat(map.get("full_name").sampleValues()).contains("Doe, John");
    }

    @Test
    @DisplayName("CSV: empty file returns 0 columns and 0 rows")
    void testCsvEmptyFile() throws IOException {
        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferCsvSchema(toStream(""));
        assertThat(result.getColumns()).isEmpty();
        assertThat(result.getRowCount()).isEqualTo(0L);

        DynamicSchemaInferenceService.InferredSchemaResult bomResult = service.inferCsvSchema(toStream("\uFEFF"));
        assertThat(bomResult.getColumns()).isEmpty();
        assertThat(bomResult.getRowCount()).isEqualTo(0L);

        DynamicSchemaInferenceService.InferredSchemaResult whitespaceResult = service.inferCsvSchema(toStream("   \n   \n"));
        assertThat(whitespaceResult.getColumns()).isEmpty();
        assertThat(whitespaceResult.getRowCount()).isEqualTo(0L);
    }

    @Test
    @DisplayName("JSON: infers types across JSON array of objects")
    void testJsonArrayOfObjects() {
        String json = "[\n" +
                "  {\"id\": 1, \"name\": \"Alice\", \"score\": 95.5, \"active\": true, \"created_at\": \"2026-03-31T10:00:00Z\"},\n" +
                "  {\"id\": 2, \"name\": \"Bob\", \"score\": 88.0, \"active\": false, \"created_at\": \"2026-04-01T12:00:00Z\"}\n" +
                "]";

        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferJsonSchema(toStream(json));

        assertThat(result.getRowCount()).isEqualTo(2L);
        Map<String, ColumnMetadata> map = result.getColumns().stream().collect(Collectors.toMap(ColumnMetadata::name, c -> c));

        assertThat(map.get("id").dataType()).isEqualTo("INTEGER");
        assertThat(map.get("name").dataType()).isEqualTo("STRING");
        assertThat(map.get("score").dataType()).isEqualTo("DOUBLE");
        assertThat(map.get("active").dataType()).isEqualTo("BOOLEAN");
        assertThat(map.get("created_at").dataType()).isEqualTo("TIMESTAMP");
    }

    @Test
    @DisplayName("JSON: extracts union of keys and correctly accounts for missing/nullable fields")
    void testJsonHeterogeneousAndMissingFields() {
        String json = "[\n" +
                "  {\"a\": 1, \"b\": \"hello\"},\n" +
                "  {\"a\": 2, \"c\": true},\n" +
                "  {\"b\": \"world\"}\n" +
                "]";

        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferJsonSchema(toStream(json));

        assertThat(result.getRowCount()).isEqualTo(3L);
        Map<String, ColumnMetadata> map = result.getColumns().stream().collect(Collectors.toMap(ColumnMetadata::name, c -> c));

        assertThat(map.keySet()).containsExactlyInAnyOrder("a", "b", "c");

        // "a" was present in 2 objects, missing in 1
        assertThat(map.get("a").isNullable()).isTrue();
        assertThat(map.get("a").nullCount()).isEqualTo(1L);
        assertThat(map.get("a").dataType()).isEqualTo("INTEGER");

        // "b" was present in 2 objects, missing in 1
        assertThat(map.get("b").isNullable()).isTrue();
        assertThat(map.get("b").nullCount()).isEqualTo(1L);
        assertThat(map.get("b").dataType()).isEqualTo("STRING");

        // "c" was present in 1 object, missing in 2
        assertThat(map.get("c").isNullable()).isTrue();
        assertThat(map.get("c").nullCount()).isEqualTo(2L);
        assertThat(map.get("c").dataType()).isEqualTo("BOOLEAN");
    }

    @Test
    @DisplayName("JSON: numeric widening promotes INTEGER + DOUBLE to DOUBLE")
    void testJsonNumericPromotion() {
        String json = "[{\"x\": 10}, {\"x\": 12.34}]";
        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferJsonSchema(toStream(json));

        assertThat(result.getColumns().get(0).dataType()).isEqualTo("DOUBLE");
    }

    @Test
    @DisplayName("JSON: inconsistent types fallback safely to STRING")
    void testJsonInconsistentTypesFallback() {
        String json = "[{\"x\": 10}, {\"x\": \"text\"}]";
        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferJsonSchema(toStream(json));

        assertThat(result.getColumns().get(0).dataType()).isEqualTo("STRING");
    }

    @Test
    @DisplayName("JSON: single root object extraction")
    void testJsonSingleObject() {
        String json = "{\"id\": 1, \"title\": \"Test\", \"flag\": true}";
        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferJsonSchema(toStream(json));

        assertThat(result.getRowCount()).isEqualTo(1L);
        Map<String, ColumnMetadata> map = result.getColumns().stream().collect(Collectors.toMap(ColumnMetadata::name, c -> c));

        assertThat(map.get("id").dataType()).isEqualTo("INTEGER");
        assertThat(map.get("title").dataType()).isEqualTo("STRING");
        assertThat(map.get("flag").dataType()).isEqualTo("BOOLEAN");
    }

    @Test
    @DisplayName("JSON: empty array and empty object handled gracefully")
    void testJsonEmptyHandling() {
        DynamicSchemaInferenceService.InferredSchemaResult arrayResult = service.inferJsonSchema(toStream("[]"));
        assertThat(arrayResult.getColumns()).isEmpty();
        assertThat(arrayResult.getRowCount()).isEqualTo(0L);

        DynamicSchemaInferenceService.InferredSchemaResult objResult = service.inferJsonSchema(toStream("{}"));
        assertThat(objResult.getColumns()).isEmpty();
        assertThat(objResult.getRowCount()).isEqualTo(1L);
    }

    @Test
    @DisplayName("JSON: malformed JSON returns empty schema without crashing")
    void testJsonMalformedSafeHandling() {
        DynamicSchemaInferenceService.InferredSchemaResult result = service.inferJsonSchema(toStream("[{\"id\": 1, \"name\":"));
        assertThat(result.getColumns()).isEmpty();
        assertThat(result.getRowCount()).isEqualTo(0L);
    }

    @Test
    @DisplayName("Timestamp recognition tests for various formats and protection against false positives")
    void testTimestampFormats() {
        assertThat(DynamicSchemaInferenceService.isTimestamp("2026-03-31")).isTrue();
        assertThat(DynamicSchemaInferenceService.isTimestamp("2026-03-31T14:30:00Z")).isTrue();
        assertThat(DynamicSchemaInferenceService.isTimestamp("2026-03-31T14:30:00+02:00")).isTrue();
        assertThat(DynamicSchemaInferenceService.isTimestamp("2026-03-31 14:30:00")).isTrue();
        assertThat(DynamicSchemaInferenceService.isTimestamp("2026/03/31")).isTrue();
        assertThat(DynamicSchemaInferenceService.isTimestamp("2026/03/31 14:30:00")).isTrue();

        // False positive protections:
        assertThat(DynamicSchemaInferenceService.isTimestamp("2026")).isFalse();
        assertThat(DynamicSchemaInferenceService.isTimestamp("123456")).isFalse();
        assertThat(DynamicSchemaInferenceService.isTimestamp("2026-02-31")).isFalse(); // invalid date
        assertThat(DynamicSchemaInferenceService.isTimestamp("Hello")).isFalse();
        assertThat(DynamicSchemaInferenceService.isTimestamp("3.14159")).isFalse();
    }
}
