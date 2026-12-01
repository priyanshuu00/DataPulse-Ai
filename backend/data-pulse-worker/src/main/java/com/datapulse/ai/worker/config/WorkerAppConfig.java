package com.datapulse.ai.worker.config;

import com.datapulse.ai.core.ports.DataProcessorPort;
import com.datapulse.ai.core.ports.DatasetEventPublisher;
import com.datapulse.ai.core.ports.DatasetRepository;
import com.datapulse.ai.core.ports.DatasetSchemaRepositoryPort;
import com.datapulse.ai.core.ports.ObjectStoragePort;
import com.datapulse.ai.core.services.DynamicSchemaInferenceService;
import com.datapulse.ai.core.services.SparkOrchestrationService;
import com.datapulse.ai.infrastructure.adapter.MinioStorageAdapter;
import com.datapulse.ai.infrastructure.adapter.SparkDataProcessorAdapter;
import com.datapulse.ai.infrastructure.mapper.DatasetMapper;
import com.datapulse.ai.infrastructure.repository.PostgresDatasetRepository;
import com.datapulse.ai.infrastructure.repository.PostgresDatasetSchemaRepository;
import com.datapulse.ai.infrastructure.repository.SpringDataDatasetRepository;
import com.datapulse.ai.infrastructure.repository.SpringDataDatasetSchemaRepository;
import com.datapulse.ai.infrastructure.repository.SpringDataDatasetVersionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.spark.sql.SparkSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;

import java.net.URI;

@Configuration
public class WorkerAppConfig {

    @Bean
    public DatasetRepository datasetRepository(SpringDataDatasetRepository springDataRepository, 
                                               SpringDataDatasetVersionRepository versionRepository,
                                               SpringDataDatasetSchemaRepository schemaRepository,
                                               DatasetMapper mapper) {
        return new PostgresDatasetRepository(springDataRepository, versionRepository, schemaRepository, mapper);
    }

    @Bean
    public DatasetSchemaRepositoryPort datasetSchemaRepositoryPort(
            SpringDataDatasetSchemaRepository springDataRepository) {
        return new PostgresDatasetSchemaRepository(springDataRepository);
    }

    @Bean
    public S3Client s3Client(
            @Value("${storage.minio.endpoint:http://localhost:9000}") String endpoint,
            @Value("${storage.minio.access-key:minioadmin}") String accessKey,
            @Value("${storage.minio.secret-key:minioadmin}") String secretKey) {
        try {
            return S3Client.builder()
                    .endpointOverride(URI.create(endpoint))
                    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey)))
                    .region(Region.US_EAST_1)
                    .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                    .build();
        } catch (Exception ex) {
            return null;
        }
    }

    @Bean
    public ObjectStoragePort objectStoragePort(
            @Autowired(required = false) S3Client s3Client,
            @Value("${storage.minio.endpoint:http://localhost:9000}") String endpoint) {
        return new MinioStorageAdapter(s3Client, endpoint);
    }

    @Bean
    public DynamicSchemaInferenceService dynamicSchemaInferenceService(ObjectMapper objectMapper) {
        return new DynamicSchemaInferenceService(objectMapper);
    }

    @Bean
    public SparkOrchestrationService sparkOrchestrationService(
            DataProcessorPort dataProcessorPort, 
            DatasetRepository datasetRepository,
            DatasetSchemaRepositoryPort schemaRepository,
            @Autowired(required = false) DatasetEventPublisher eventPublisher) {
        return new SparkOrchestrationService(dataProcessorPort, datasetRepository, schemaRepository, eventPublisher);
    }

    @Bean
    public ObjectMapper objectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.findAndRegisterModules();
        return mapper;
    }
}
