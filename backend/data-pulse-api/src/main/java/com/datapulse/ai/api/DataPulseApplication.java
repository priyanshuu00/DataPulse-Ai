package com.datapulse.ai.api;

import com.datapulse.ai.infrastructure.config.SharedStorageAndDatabaseInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@SpringBootApplication(scanBasePackages = "com.datapulse.ai")
@EnableJpaRepositories(basePackages = "com.datapulse.ai.infrastructure.repository")
@EntityScan(basePackages = "com.datapulse.ai.infrastructure.entity")
public class DataPulseApplication {

    private static final Logger log = LoggerFactory.getLogger(DataPulseApplication.class);

    public static void main(String[] args) {
        SharedStorageAndDatabaseInitializer.initialize(args);
        SpringApplication.run(DataPulseApplication.class, args);
    }
}
