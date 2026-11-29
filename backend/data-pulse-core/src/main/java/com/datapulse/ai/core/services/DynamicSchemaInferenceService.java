package com.datapulse.ai.core.services;

import com.datapulse.ai.core.domain.ColumnMetadata;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Dynamic schema column type inference service for CSV and JSON datasets.
 * Inspects row values within a configurable sample window (default 200) without
 * loading entire files into memory. Implements numeric type promotion and safe fallbacks.
 */
public class DynamicSchemaInferenceService {

    public static final int DEFAULT_SAMPLE_LIMIT = 200;
    public static final int MAX_SAMPLE_VALUES = 5;

    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile(
        "^\\d{4}[-/]\\d{2}[-/]\\d{2}([T ]\\d{2}:\\d{2}(:\\d{2}(\\.\\d+)?)?(Z|[+-]\\d{2}:?\\d{2})?)?$"
    );

    private static final Pattern INTEGER_PATTERN = Pattern.compile("^[-+]?[0-9]+$");
    private static final Pattern DOUBLE_PATTERN = Pattern.compile(
        "^[-+]?([0-9]+\\.[0-9]*|\\.[0-9]+|[0-9]+)([eE][-+]?[0-9]+)?$"
    );

    private final ObjectMapper objectMapper;
    private final int sampleLimit;

    public DynamicSchemaInferenceService() {
        this(new ObjectMapper(), DEFAULT_SAMPLE_LIMIT);
    }

    public DynamicSchemaInferenceService(ObjectMapper objectMapper) {
        this(objectMapper, DEFAULT_SAMPLE_LIMIT);
    }

    public DynamicSchemaInferenceService(ObjectMapper objectMapper, int sampleLimit) {
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
        this.sampleLimit = sampleLimit > 0 ? sampleLimit : DEFAULT_SAMPLE_LIMIT;
    }

    public static class InferredSchemaResult {
        private final List<ColumnMetadata> columns;
        private final long rowCount;

        public InferredSchemaResult(List<ColumnMetadata> columns, long rowCount) {
            this.columns = columns != null ? columns : Collections.emptyList();
            this.rowCount = rowCount;
        }

        public List<ColumnMetadata> getColumns() {
            return columns;
        }

        public long getRowCount() {
            return rowCount;
        }
    }

    private static class ColumnStats {
        final String name;
        String dataType = null;
        boolean isNullable = false;
        long nullCount = 0;
        long presenceCount = 0;
        final Set<String> sampleValues = new LinkedHashSet<>();

        ColumnStats(String name) {
            this.name = name;
        }
    }

    /**
     * Infer schema and count rows for a CSV dataset.
     */
    public InferredSchemaResult inferCsvSchema(InputStream is) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        String header = reader.readLine();
        if (header == null) {
            return new InferredSchemaResult(Collections.emptyList(), 0);
        }

        if (header.startsWith("\uFEFF")) {
            header = header.substring(1);
        }

        if (header.isBlank()) {
            return new InferredSchemaResult(Collections.emptyList(), 0);
        }

        List<String> rawHeaders = parseCsvLine(header);
        if (rawHeaders.isEmpty() || rawHeaders.stream().allMatch(String::isBlank)) {
            return new InferredSchemaResult(Collections.emptyList(), 0);
        }

        // Deduplicate and clean headers
        List<String> headers = new ArrayList<>();
        Set<String> seenHeaders = new HashSet<>();
        for (int i = 0; i < rawHeaders.size(); i++) {
            String h = rawHeaders.get(i).trim();
            if (h.isEmpty()) {
                h = "col_" + (i + 1);
            }
            String base = h;
            int counter = 1;
            while (seenHeaders.contains(h)) {
                h = base + "_" + counter++;
            }
            seenHeaders.add(h);
            headers.add(h);
        }

        List<ColumnStats> statsList = new ArrayList<>(headers.size());
        for (String h : headers) {
            statsList.add(new ColumnStats(h));
        }

        long sampledRowCount = 0;
        String line;
        while (sampledRowCount < sampleLimit && (line = reader.readLine()) != null) {
            if (line.trim().isEmpty()) {
                continue;
            }
            List<String> tokens = parseCsvLine(line);
            for (int i = 0; i < headers.size(); i++) {
                ColumnStats stats = statsList.get(i);
                String val = (i < tokens.size()) ? tokens.get(i).trim() : "";
                if (val.isEmpty() || "null".equalsIgnoreCase(val)) {
                    stats.nullCount++;
                    stats.isNullable = true;
                } else {
                    stats.presenceCount++;
                    if (stats.sampleValues.size() < MAX_SAMPLE_VALUES) {
                        stats.sampleValues.add(val);
                    }
                    String type = inferType(val);
                    stats.dataType = promoteType(stats.dataType, type);
                }
            }
            sampledRowCount++;
        }

        // Count remaining lines efficiently without memory allocation
        long totalRows = sampledRowCount;
        while ((line = reader.readLine()) != null) {
            if (!line.trim().isEmpty()) {
                totalRows++;
            }
        }

        List<ColumnMetadata> columns = new ArrayList<>(headers.size());
        for (ColumnStats stats : statsList) {
            String finalType = stats.dataType != null ? stats.dataType : "STRING";
            boolean nullable = stats.isNullable || (stats.nullCount > 0);
            long nullCount = stats.nullCount;

            String sampleValJson = null;
            if (!stats.sampleValues.isEmpty()) {
                try {
                    sampleValJson = objectMapper.writeValueAsString(stats.sampleValues);
                } catch (Exception ignored) {}
            }

            columns.add(new ColumnMetadata(
                UUID.randomUUID(),
                stats.name,
                finalType,
                nullable,
                null,
                nullCount,
                sampleValJson
            ));
        }

        return new InferredSchemaResult(columns, totalRows);
    }

    /**
     * Infer schema and count rows for a JSON dataset (array of objects or single root object).
     */
    public InferredSchemaResult inferJsonSchema(InputStream is) {
        LinkedHashMap<String, ColumnStats> statsMap = new LinkedHashMap<>();
        long totalRowCount = 0;
        int sampledCount = 0;

        try (JsonParser parser = objectMapper.getFactory().createParser(is)) {
            JsonToken token = parser.nextToken();
            if (token == null) {
                return new InferredSchemaResult(Collections.emptyList(), 0);
            }

            if (token == JsonToken.START_ARRAY) {
                while ((token = parser.nextToken()) != null && token != JsonToken.END_ARRAY) {
                    if (token == JsonToken.START_OBJECT) {
                        if (sampledCount < sampleLimit) {
                            JsonNode node = objectMapper.readTree(parser);
                            Set<String> fieldsInThisObject = new HashSet<>();
                            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
                            while (fields.hasNext()) {
                                Map.Entry<String, JsonNode> entry = fields.next();
                                String colName = entry.getKey();
                                fieldsInThisObject.add(colName);
                                ColumnStats stats = statsMap.computeIfAbsent(colName, ColumnStats::new);

                                JsonNode val = entry.getValue();
                                if (val == null || val.isNull()) {
                                    stats.nullCount++;
                                    stats.isNullable = true;
                                } else {
                                    stats.presenceCount++;
                                    if (stats.sampleValues.size() < MAX_SAMPLE_VALUES) {
                                        stats.sampleValues.add(val.isValueNode() ? val.asText() : val.toString());
                                    }
                                    String type = inferJsonNodeType(val);
                                    stats.dataType = promoteType(stats.dataType, type);
                                }
                            }

                            // Account for previously seen columns missing in this object
                            for (Map.Entry<String, ColumnStats> entry : statsMap.entrySet()) {
                                if (!fieldsInThisObject.contains(entry.getKey())) {
                                    entry.getValue().nullCount++;
                                    entry.getValue().isNullable = true;
                                }
                            }

                            sampledCount++;
                        } else {
                            parser.skipChildren();
                        }
                        totalRowCount++;
                    } else {
                        // Non-object item in array
                        parser.skipChildren();
                    }
                }
            } else if (token == JsonToken.START_OBJECT) {
                JsonNode node = objectMapper.readTree(parser);
                totalRowCount = 1;
                sampledCount = 1;
                Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> entry = fields.next();
                    String colName = entry.getKey();
                    ColumnStats stats = statsMap.computeIfAbsent(colName, ColumnStats::new);
                    JsonNode val = entry.getValue();
                    if (val == null || val.isNull()) {
                        stats.nullCount++;
                        stats.isNullable = true;
                    } else {
                        stats.presenceCount++;
                        if (stats.sampleValues.size() < MAX_SAMPLE_VALUES) {
                            stats.sampleValues.add(val.isValueNode() ? val.asText() : val.toString());
                        }
                        String type = inferJsonNodeType(val);
                        stats.dataType = promoteType(stats.dataType, type);
                    }
                }
            }
        } catch (Exception e) {
            // Malformed JSON safely caught, returning empty schema
            return new InferredSchemaResult(Collections.emptyList(), 0);
        }

        if (statsMap.isEmpty()) {
            return new InferredSchemaResult(Collections.emptyList(), totalRowCount);
        }

        List<ColumnMetadata> columns = new ArrayList<>(statsMap.size());
        for (ColumnStats stats : statsMap.values()) {
            String finalType = stats.dataType != null ? stats.dataType : "STRING";
            boolean nullable = stats.isNullable || (stats.nullCount > 0);
            long nullCount = stats.nullCount;

            // Account for objects processed before this column was first encountered
            if (sampledCount > 0 && (stats.presenceCount + stats.nullCount) < sampledCount) {
                long missingPrior = sampledCount - (stats.presenceCount + stats.nullCount);
                nullCount += missingPrior;
                nullable = true;
            }

            String sampleValJson = null;
            if (!stats.sampleValues.isEmpty()) {
                try {
                    sampleValJson = objectMapper.writeValueAsString(stats.sampleValues);
                } catch (Exception ignored) {}
            }

            columns.add(new ColumnMetadata(
                UUID.randomUUID(),
                stats.name,
                finalType,
                nullable,
                null,
                nullCount,
                sampleValJson
            ));
        }

        return new InferredSchemaResult(columns, totalRowCount);
    }

    /**
     * Parse a CSV line into tokens adhering to RFC-4180 quotes.
     */
    public static List<String> parseCsvLine(String line) {
        if (line == null || line.trim().isEmpty()) {
            return Collections.emptyList();
        }

        List<String> tokens = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '\"') {
                    sb.append('\"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (c == ',' && !inQuotes) {
                tokens.add(sb.toString().trim());
                sb.setLength(0);
            } else {
                sb.append(c);
            }
        }
        tokens.add(sb.toString().trim());

        List<String> cleaned = new ArrayList<>(tokens.size());
        for (String t : tokens) {
            String s = t.trim();
            if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) {
                s = s.substring(1, s.length() - 1).trim();
            }
            cleaned.add(s);
        }
        return cleaned;
    }

    /**
     * Type promotion lattice:
     * INTEGER + DOUBLE -> DOUBLE
     * Incompatible or mixed with STRING -> STRING
     */
    public static String promoteType(String currentType, String newType) {
        if (currentType == null) return newType;
        if (newType == null) return currentType;
        if (currentType.equals(newType)) return currentType;
        if (currentType.equals("STRING") || newType.equals("STRING")) return "STRING";
        if ((currentType.equals("INTEGER") && newType.equals("DOUBLE")) ||
            (currentType.equals("DOUBLE") && newType.equals("INTEGER"))) {
            return "DOUBLE";
        }
        return "STRING";
    }

    /**
     * Infer data type for a scalar string token.
     */
    public static String inferType(String val) {
        if (val == null || val.isBlank()) return null;
        String trimmed = val.trim();
        if (isBoolean(trimmed)) {
            return "BOOLEAN";
        }
        if (isInteger(trimmed)) {
            return "INTEGER";
        }
        if (isDouble(trimmed)) {
            return "DOUBLE";
        }
        if (isTimestamp(trimmed)) {
            return "TIMESTAMP";
        }
        return "STRING";
    }

    private String inferJsonNodeType(JsonNode val) {
        if (val.isBoolean()) {
            return "BOOLEAN";
        }
        if (val.isIntegralNumber()) {
            return "INTEGER";
        }
        if (val.isFloatingPointNumber()) {
            return "DOUBLE";
        }
        if (val.isTextual()) {
            String text = val.asText();
            if (isTimestamp(text)) {
                return "TIMESTAMP";
            }
            return "STRING";
        }
        return "STRING";
    }

    public static boolean isBoolean(String val) {
        if (val == null || val.isBlank()) return false;
        return "true".equalsIgnoreCase(val) || "false".equalsIgnoreCase(val);
    }

    public static boolean isInteger(String val) {
        if (val == null || val.isBlank()) return false;
        if (!INTEGER_PATTERN.matcher(val).matches()) return false;
        try {
            Long.parseLong(val);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static boolean isDouble(String val) {
        if (val == null || val.isBlank()) return false;
        if (!val.contains(".") && !val.contains("e") && !val.contains("E")) {
            return false;
        }
        if (!DOUBLE_PATTERN.matcher(val).matches()) return false;
        try {
            Double.parseDouble(val);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    public static boolean isTimestamp(String val) {
        if (val == null || val.isBlank()) return false;
        if (!TIMESTAMP_PATTERN.matcher(val).matches()) return false;
        try {
            try {
                Instant.parse(val);
                return true;
            } catch (Exception ignored) {}

            try {
                OffsetDateTime.parse(val);
                return true;
            } catch (Exception ignored) {}

            try {
                LocalDateTime.parse(val);
                return true;
            } catch (Exception ignored) {}

            try {
                LocalDate.parse(val);
                return true;
            } catch (Exception ignored) {}

            String normalized = val.replace('/', '-');
            try {
                if (normalized.contains(" ")) {
                    DateTimeFormatter f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
                    LocalDateTime.parse(normalized, f);
                    return true;
                } else {
                    LocalDate.parse(normalized);
                    return true;
                }
            } catch (Exception ignored) {}
        } catch (Exception ignored) {}
        return false;
    }
}
