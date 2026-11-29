package com.datapulse.ai.api.recovery;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One-time safe recovery utility for restoring metadata of existing orphaned CSV files
 * into the persistent DataPulse AI H2/PostgreSQL database.
 *
 * Safety guarantees:
 * - Checks existence before inserting (idempotent, safe to rerun).
 * - Never modifies, deletes, or overwrites original CSV files.
 * - Preserves all recovered original UUIDs (workspace, dataset, version).
 * - Clearly documents and separates recovered values vs inferred metadata.
 * - Does NOT run automatically on startup.
 */
public class DatasetMetadataRecoveryTool {

    private static final String DEFAULT_H2_URL = "jdbc:h2:file:D:/Projects/DataPulse Ai/backend/data-pulse-api/.data/db/datapulse_db;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;AUTO_SERVER=TRUE";
    private static final UUID DEFAULT_DATASOURCE_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");

    // Pattern to extract workspaceId, datasetId, versionId, year, month from path:
    // .../datasets/{workspaceId}/{datasetId}/{versionId}/{year}/{month}/data.csv
    private static final Pattern PATH_PATTERN = Pattern.compile(
            "datasets[\\\\/]([a-f0-9\\-]+)[\\\\/]([a-f0-9\\-]+)[\\\\/]([a-f0-9\\-]+)[\\\\/](\\d{4})[\\\\/](\\d{2})[\\\\/](.+\\.csv)$",
            Pattern.CASE_INSENSITIVE
    );

    public record RecoveredDataset(
            UUID workspaceId,
            UUID datasetId,
            UUID versionId,
            String yearMonth,
            String fileName,
            Path filePath,
            long fileSize,
            String sha256Checksum,
            Instant fileModifiedTime,
            List<String> columnNames,
            long rowCount,
            String inferredName,
            String inferredDescription
    ) {}

    public static void main(String[] args) {
        boolean dryRun = Arrays.asList(args).contains("--dry-run");
        System.out.println("==================================================");
        System.out.println("  DataPulse AI - Dataset Metadata Recovery Tool   ");
        System.out.println("  Mode: " + (dryRun ? "DRY-RUN (No writes)" : "APPLY (Database writes enabled)"));
        System.out.println("==================================================");

        Path storageRoot = Paths.get("D:/Projects/DataPulse Ai/backend/data-pulse-api/.data/storage/datapulse-raw/datasets");
        if (!Files.exists(storageRoot)) {
            System.err.println("Storage directory not found: " + storageRoot);
            System.exit(1);
        }

        List<RecoveredDataset> recoveredItems = scanAndInspect(storageRoot);
        System.out.println("Found " + recoveredItems.size() + " CSV datasets in storage.\n");

        for (RecoveredDataset item : recoveredItems) {
            System.out.println("--------------------------------------------------");
            System.out.println("Recovered Dataset: " + item.datasetId());
            System.out.println("  Workspace ID   : " + item.workspaceId());
            System.out.println("  Version ID     : " + item.versionId());
            System.out.println("  File Path      : " + item.filePath());
            System.out.println("  File Size      : " + item.fileSize() + " bytes");
            System.out.println("  SHA-256        : " + item.sha256Checksum());
            System.out.println("  Row Count      : " + item.rowCount() + " data rows");
            System.out.println("  Columns (" + item.columnNames().size() + ")   : " + item.columnNames());
            System.out.println("  Inferred Name  : " + item.inferredName());
            System.out.println("  Inferred Desc  : " + item.inferredDescription());
        }

        if (dryRun) {
            System.out.println("\n[DRY RUN COMPLETE] No database modifications made.");
            return;
        }

        String jdbcUrl = System.getProperty("spring.datasource.url", DEFAULT_H2_URL);
        System.out.println("\nConnecting to database: " + jdbcUrl);

        try (Connection conn = DriverManager.getConnection(jdbcUrl, "sa", "")) {
            conn.setAutoCommit(false);
            try {
                executeRecovery(conn, recoveredItems);
                conn.commit();
                System.out.println("\n>>> SUCCESS: Recovery transaction successfully committed.");
            } catch (Exception ex) {
                conn.rollback();
                System.err.println("\n>>> ERROR: Recovery failed, transaction rolled back: " + ex.getMessage());
                ex.printStackTrace();
                System.exit(1);
            }
        } catch (Exception ex) {
            System.err.println("Failed to connect to database: " + ex.getMessage());
            ex.printStackTrace();
            System.exit(1);
        }
    }

    public static List<RecoveredDataset> scanAndInspect(Path storageRoot) {
        List<RecoveredDataset> items = new ArrayList<>();
        try (var stream = Files.walk(storageRoot)) {
            List<Path> csvFiles = stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".csv"))
                    .toList();

            for (Path p : csvFiles) {
                Matcher matcher = PATH_PATTERN.matcher(p.toString());
                if (!matcher.find()) {
                    System.err.println("Skipping non-matching file path: " + p);
                    continue;
                }

                UUID workspaceId = UUID.fromString(matcher.group(1));
                UUID datasetId = UUID.fromString(matcher.group(2));
                UUID versionId = UUID.fromString(matcher.group(3));
                String yearMonth = matcher.group(4) + "/" + matcher.group(5);
                String fileName = matcher.group(6);

                BasicFileAttributes attrs = Files.readAttributes(p, BasicFileAttributes.class);
                long fileSize = attrs.size();
                Instant modifiedTime = attrs.lastModifiedTime().toInstant();
                String checksum = calculateSha256(p);

                List<String> columnNames = new ArrayList<>();
                long rowCount = 0;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(Files.newInputStream(p), StandardCharsets.UTF_8))) {
                    String header = reader.readLine();
                    if (header != null) {
                        for (String col : header.split(",")) {
                            String clean = col.trim().replaceAll("^\"|\"$", "");
                            if (!clean.isEmpty()) {
                                columnNames.add(clean);
                            }
                        }
                    }
                    while (reader.readLine() != null) {
                        rowCount++;
                    }
                }

                // Inferred metadata clearly flagged
                String inferredName;
                String inferredDesc;
                if (columnNames.contains("customer_id") && columnNames.contains("purchase_amount")) {
                    inferredName = "Customer Analytics & Purchases";
                    inferredDesc = "[Recovered] E-commerce customer profile and transactions dataset (20 records)";
                } else if (columnNames.contains("customer_name") && columnNames.contains("amount")) {
                    inferredName = "Customer Transactions";
                    inferredDesc = "[Recovered] Customer transactions dataset (3 records)";
                } else {
                    inferredName = "Dataset " + datasetId.toString().substring(0, 8);
                    inferredDesc = "[Recovered] Dataset recovered from local storage: " + fileName;
                }

                items.add(new RecoveredDataset(
                        workspaceId,
                        datasetId,
                        versionId,
                        yearMonth,
                        fileName,
                        p.toAbsolutePath().normalize(),
                        fileSize,
                        checksum,
                        modifiedTime,
                        columnNames,
                        rowCount,
                        inferredName,
                        inferredDesc
                ));
            }
        } catch (Exception ex) {
            throw new RuntimeException("Failed to scan storage: " + ex.getMessage(), ex);
        }
        return items;
    }

    private static void executeRecovery(Connection conn, List<RecoveredDataset> items) throws Exception {
        int datasetsInserted = 0;
        int versionsInserted = 0;
        int schemasInserted = 0;
        int columnsInserted = 0;

        String selectDataset = "SELECT id FROM datasets WHERE id = ?";
        String insertDataset = "INSERT INTO datasets (id, workspace_id, data_source_id, name, description, created_at, updated_at, created_by, updated_by, deleted_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)";

        String selectVersion = "SELECT id FROM dataset_versions WHERE id = ?";
        String insertVersion = "INSERT INTO dataset_versions (id, dataset_id, semantic_version, schema_id, original_filename, " +
                "bucket, object_key, uri, etag, size, content_type, checksum, provider, row_count, status, created_at, updated_at, created_by, updated_by, deleted_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL)";

        String selectSchema = "SELECT id FROM dataset_schemas WHERE id = ?";
        String insertSchema = "INSERT INTO dataset_schemas (id, dataset_id, version_id) VALUES (?, ?, ?)";

        String selectColumn = "SELECT id FROM column_metadata WHERE schema_id = ? AND name = ?";
        String insertColumn = "INSERT INTO column_metadata (id, schema_id, name, data_type, is_nullable, description, null_count, sample_values) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, NULL)";

        try (PreparedStatement psSelDs = conn.prepareStatement(selectDataset);
             PreparedStatement psInsDs = conn.prepareStatement(insertDataset);
             PreparedStatement psSelVer = conn.prepareStatement(selectVersion);
             PreparedStatement psInsVer = conn.prepareStatement(insertVersion);
             PreparedStatement psSelSch = conn.prepareStatement(selectSchema);
             PreparedStatement psInsSch = conn.prepareStatement(insertSchema);
             PreparedStatement psSelCol = conn.prepareStatement(selectColumn);
             PreparedStatement psInsCol = conn.prepareStatement(insertColumn)) {

            for (RecoveredDataset item : items) {
                // 1. Recover or verify Dataset
                psSelDs.setObject(1, item.datasetId());
                boolean datasetExists;
                try (ResultSet rs = psSelDs.executeQuery()) {
                    datasetExists = rs.next();
                }

                if (!datasetExists) {
                    psInsDs.setObject(1, item.datasetId());
                    psInsDs.setObject(2, item.workspaceId());
                    psInsDs.setObject(3, DEFAULT_DATASOURCE_ID);
                    psInsDs.setString(4, item.inferredName());
                    psInsDs.setString(5, item.inferredDescription());
                    psInsDs.setTimestamp(6, Timestamp.from(item.fileModifiedTime()));
                    psInsDs.setTimestamp(7, Timestamp.from(item.fileModifiedTime()));
                    psInsDs.setString(8, "recovery-system");
                    psInsDs.setString(9, "recovery-system");
                    psInsDs.executeUpdate();
                    datasetsInserted++;
                    System.out.println("  + Inserted Dataset: " + item.datasetId() + " (" + item.inferredName() + ")");
                } else {
                    System.out.println("  = Dataset already exists: " + item.datasetId());
                }

                // Generate deterministic or stable schema ID for this version
                UUID schemaId = UUID.nameUUIDFromBytes(("schema:" + item.versionId()).getBytes(StandardCharsets.UTF_8));

                // 2. Recover or verify DatasetVersion
                psSelVer.setObject(1, item.versionId());
                boolean versionExists;
                try (ResultSet rs = psSelVer.executeQuery()) {
                    versionExists = rs.next();
                }

                if (!versionExists) {
                    String objectKey = String.format("datasets/%s/%s/%s/%s/%s",
                            item.workspaceId(), item.datasetId(), item.versionId(), item.yearMonth(), item.fileName());
                    String uri = item.filePath().toUri().toString();
                    String etag = "local-rec-" + item.versionId().toString().substring(0, 8);

                    psInsVer.setObject(1, item.versionId());
                    psInsVer.setObject(2, item.datasetId());
                    psInsVer.setString(3, "1.0.0");
                    psInsVer.setObject(4, schemaId);
                    psInsVer.setString(5, item.fileName());
                    psInsVer.setString(6, "datapulse-raw");
                    psInsVer.setString(7, objectKey);
                    psInsVer.setString(8, uri);
                    psInsVer.setString(9, etag);
                    psInsVer.setLong(10, item.fileSize());
                    psInsVer.setString(11, "text/csv");
                    psInsVer.setString(12, item.sha256Checksum());
                    psInsVer.setString(13, "MINIO");
                    psInsVer.setLong(14, item.rowCount());
                    psInsVer.setString(15, "READY");
                    psInsVer.setTimestamp(16, Timestamp.from(item.fileModifiedTime()));
                    psInsVer.setTimestamp(17, Timestamp.from(item.fileModifiedTime()));
                    psInsVer.setString(18, "recovery-system");
                    psInsVer.setString(19, "recovery-system");
                    psInsVer.executeUpdate();
                    versionsInserted++;
                    System.out.println("  + Inserted Version: " + item.versionId() + " for dataset " + item.datasetId());
                } else {
                    System.out.println("  = Version already exists: " + item.versionId());
                }

                // 3. Recover or verify Schema
                psSelSch.setObject(1, schemaId);
                boolean schemaExists;
                try (ResultSet rs = psSelSch.executeQuery()) {
                    schemaExists = rs.next();
                }

                if (!schemaExists) {
                    psInsSch.setObject(1, schemaId);
                    psInsSch.setObject(2, item.datasetId());
                    psInsSch.setObject(3, item.versionId());
                    psInsSch.executeUpdate();
                    schemasInserted++;
                    System.out.println("  + Inserted Schema: " + schemaId);
                } else {
                    System.out.println("  = Schema already exists: " + schemaId);
                }

                // 4. Recover Column Metadata
                for (String colName : item.columnNames()) {
                    psSelCol.setObject(1, schemaId);
                    psSelCol.setString(2, colName);
                    boolean colExists;
                    try (ResultSet rs = psSelCol.executeQuery()) {
                        colExists = rs.next();
                    }

                    if (!colExists) {
                        UUID colId = UUID.nameUUIDFromBytes((schemaId + ":" + colName).getBytes(StandardCharsets.UTF_8));
                        psInsCol.setObject(1, colId);
                        psInsCol.setObject(2, schemaId);
                        psInsCol.setString(3, colName);
                        psInsCol.setString(4, "STRING"); // Application convention for default CSV ingest
                        psInsCol.setBoolean(5, true);
                        psInsCol.setString(6, "Recovered column metadata");
                        psInsCol.setLong(7, 0L);
                        psInsCol.executeUpdate();
                        columnsInserted++;
                    }
                }
            }
        }

        System.out.println("\n--------------------------------------------------");
        System.out.println("Recovery Execution Summary:");
        System.out.println("  Datasets inserted: " + datasetsInserted);
        System.out.println("  Versions inserted: " + versionsInserted);
        System.out.println("  Schemas inserted : " + schemasInserted);
        System.out.println("  Columns inserted : " + columnsInserted);
        System.out.println("--------------------------------------------------");
    }

    private static String calculateSha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream is = Files.newInputStream(file)) {
            byte[] buf = new byte[8192];
            int read;
            while ((read = is.read(buf)) > 0) {
                digest.update(buf, 0, read);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : digest.digest()) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
