package com.datapulse.ai.infrastructure.adapter;

import com.datapulse.ai.core.domain.ColumnMetadata;
import com.datapulse.ai.core.domain.DatasetSchema;
import com.datapulse.ai.core.domain.ProcessingResult;
import com.datapulse.ai.core.domain.StorageObject;
import com.datapulse.ai.core.ports.DataProcessorPort;
import com.datapulse.ai.core.ports.ObjectStoragePort;
import com.datapulse.ai.core.services.DynamicSchemaInferenceService;
import org.apache.spark.sql.Dataset;
import org.apache.spark.sql.Row;
import org.apache.spark.sql.SparkSession;
import org.apache.spark.sql.types.StructField;
import org.apache.spark.sql.types.StructType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Component
public class SparkDataProcessorAdapter implements DataProcessorPort {

    private static final Logger log = LoggerFactory.getLogger(SparkDataProcessorAdapter.class);
    private final SparkSession sparkSession;
    private final ObjectStoragePort storagePort;
    private final DynamicSchemaInferenceService schemaInferenceService;

    @Autowired
    public SparkDataProcessorAdapter(
            @Autowired(required = false) SparkSession sparkSession,
            ObjectStoragePort storagePort,
            @Autowired(required = false) DynamicSchemaInferenceService schemaInferenceService) {
        this.sparkSession = sparkSession;
        this.storagePort = Objects.requireNonNull(storagePort, "storagePort must not be null");
        this.schemaInferenceService = schemaInferenceService != null ? schemaInferenceService : new DynamicSchemaInferenceService();
    }

    public SparkDataProcessorAdapter(SparkSession sparkSession, ObjectStoragePort storagePort) {
        this(sparkSession, storagePort, new DynamicSchemaInferenceService());
    }

    @Override
    public ProcessingResult processDataset(UUID datasetId, UUID versionId, StorageObject storageObject) {
        long startTime = System.currentTimeMillis();
        String objectKey = storageObject != null && storageObject.objectKey() != null
                ? storageObject.objectKey().toLowerCase()
                : "";

        log.info("Starting processing for datasetId={} versionId={} objectKey={}", datasetId, versionId, objectKey);

        // 1. If Parquet and Spark is active, execute via SparkSession
        if (objectKey.endsWith(".parquet") && sparkSession != null) {
            return processWithSpark(datasetId, versionId, storageObject, startTime);
        }

        // 2. Multi-format streaming processing via ObjectStoragePort & DynamicSchemaInferenceService
        try (InputStream stream = storagePort.openStream(storageObject)) {
            DynamicSchemaInferenceService.InferredSchemaResult result;
            String format;
            if (objectKey.endsWith(".json")) {
                format = "json";
                result = schemaInferenceService.inferJsonSchema(stream);
            } else {
                format = "csv";
                result = schemaInferenceService.inferCsvSchema(stream);
            }

            DatasetSchema datasetSchema = new DatasetSchema(
                    UUID.randomUUID(),
                    datasetId,
                    versionId,
                    result.getColumns()
            );

            long duration = System.currentTimeMillis() - startTime;
            log.info("Completed streaming processing for versionId={} in {}ms. Format: {}, Rows: {}, Cols: {}",
                    versionId, duration, format, result.getRowCount(), result.getColumns().size());

            return new ProcessingResult(
                    versionId,
                    datasetSchema,
                    result.getRowCount(),
                    (long) result.getColumns().size(),
                    storageObject != null ? storageObject.size() : 0L,
                    format,
                    duration
            );
        } catch (Exception ex) {
            log.error("Failed to process dataset version {} via storage stream: {}", versionId, ex.getMessage(), ex);
            throw new RuntimeException("Storage stream processing failed for version " + versionId, ex);
        }
    }

    private ProcessingResult processWithSpark(UUID datasetId, UUID versionId, StorageObject storageObject, long startTime) {
        String s3aPath = String.format("s3a://%s/%s", storageObject.bucket(), storageObject.objectKey());
        try {
            Dataset<Row> df = sparkSession.read().parquet(s3aPath);
            long rowCount = df.count();
            StructType schema = df.schema();

            List<ColumnMetadata> columns = new ArrayList<>();
            for (StructField field : schema.fields()) {
                columns.add(new ColumnMetadata(
                        UUID.randomUUID(),
                        field.name(),
                        field.dataType().typeName(),
                        field.nullable(),
                        "Inferred from Spark",
                        0L,
                        ""
                ));
            }

            DatasetSchema datasetSchema = new DatasetSchema(
                    UUID.randomUUID(),
                    datasetId,
                    versionId,
                    columns
            );

            long duration = System.currentTimeMillis() - startTime;
            log.info("Completed Spark processing for versionId={} in {}ms. Rows: {}, Cols: {}",
                    versionId, duration, rowCount, columns.size());

            return new ProcessingResult(
                    versionId,
                    datasetSchema,
                    rowCount,
                    (long) columns.size(),
                    storageObject != null ? storageObject.size() : 0L,
                    "parquet",
                    duration
            );
        } catch (Exception e) {
            log.error("Spark processing failed for versionId={}", versionId, e);
            throw new RuntimeException("Spark processing failed for version " + versionId, e);
        }
    }
}
