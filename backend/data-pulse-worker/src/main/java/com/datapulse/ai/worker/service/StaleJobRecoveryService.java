package com.datapulse.ai.worker.service;

import com.datapulse.ai.core.domain.DatasetVersion;
import com.datapulse.ai.core.domain.VersionStatus;
import com.datapulse.ai.core.ports.DatasetEventPublisher;
import com.datapulse.ai.core.ports.DatasetRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Service
public class StaleJobRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(StaleJobRecoveryService.class);

    private final DatasetRepository datasetRepository;
    private final DatasetEventPublisher eventPublisher;
    private final long staleThresholdMinutes;

    public StaleJobRecoveryService(
            DatasetRepository datasetRepository,
            @Autowired(required = false) DatasetEventPublisher eventPublisher,
            @Value("${datapulse.worker.stale-threshold-minutes:10}") long staleThresholdMinutes) {
        this.datasetRepository = datasetRepository;
        this.eventPublisher = eventPublisher;
        this.staleThresholdMinutes = staleThresholdMinutes;
    }

    @Scheduled(fixedDelayString = "${datapulse.worker.stale-check-interval-ms:60000}")
    public void recoverStaleJobs() {
        Instant threshold = Instant.now().minus(Duration.ofMinutes(staleThresholdMinutes));
        List<VersionStatus> staleStatuses = List.of(VersionStatus.VALIDATING, VersionStatus.PROCESSING);

        List<DatasetVersion> staleVersions = datasetRepository.findStaleVersions(staleStatuses, threshold);
        if (staleVersions.isEmpty()) {
            return;
        }

        log.warn("Found {} stale dataset versions stuck in validating/processing older than {} minutes",
                staleVersions.size(), staleThresholdMinutes);

        for (DatasetVersion version : staleVersions) {
            log.info("Resetting stale version {} from {} back to UPLOADED for retry",
                    version.id(), version.status());
            boolean reset = datasetRepository.updateVersionStatusConditionally(
                    version.id(),
                    VersionStatus.UPLOADED,
                    version.status()
            );
            if (reset && eventPublisher != null) {
                eventPublisher.publishVersionCreatedEvent(version, "recovery-" + version.id(), "trace-recovery");
            }
        }
    }
}
