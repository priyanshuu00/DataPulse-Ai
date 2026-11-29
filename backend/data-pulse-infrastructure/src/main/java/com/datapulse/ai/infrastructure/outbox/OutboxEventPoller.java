package com.datapulse.ai.infrastructure.outbox;

import com.datapulse.ai.infrastructure.entity.OutboxEventEntity;
import com.datapulse.ai.infrastructure.entity.OutboxStatus;
import com.datapulse.ai.infrastructure.repository.SpringDataOutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Component
public class OutboxEventPoller {

    private static final Logger log = LoggerFactory.getLogger(OutboxEventPoller.class);

    private final SpringDataOutboxEventRepository outboxRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @Value("${datapulse.outbox.poller.batch-size:50}")
    private int batchSize = 50;

    @Value("${datapulse.outbox.poller.max-retries:50}")
    private int maxRetries = 50;

    @Value("${datapulse.outbox.poller.in-flight-timeout-seconds:5}")
    private int inFlightTimeoutSeconds = 5;

    public OutboxEventPoller(SpringDataOutboxEventRepository outboxRepository,
                             KafkaTemplate<String, Object> kafkaTemplate) {
        this.outboxRepository = outboxRepository;
        this.kafkaTemplate = kafkaTemplate;
    }

    @Scheduled(fixedDelayString = "${datapulse.outbox.poller.delay-ms:5000}")
    public void scheduledPoll() {
        pollAndPublish();
    }

    @Transactional
    public int pollAndPublish() {
        if (outboxRepository == null || kafkaTemplate == null) {
            return 0;
        }

        // 1. Reclaim stale IN_FLIGHT events (process crash/restart recovery)
        Instant staleThreshold = Instant.now().minusSeconds(inFlightTimeoutSeconds);
        List<OutboxEventEntity> stale = outboxRepository.findByStatusAndLastAttemptAtBefore(
                OutboxStatus.IN_FLIGHT, staleThreshold, PageRequest.of(0, batchSize));
        for (OutboxEventEntity e : stale) {
            log.warn("Reclaiming stale IN_FLIGHT outbox event {}", e.getId());
            outboxRepository.recordAttemptFailure(e.getId(), OutboxStatus.PENDING,
                    "Reclaimed stale IN_FLIGHT execution after timeout", Instant.now());
        }

        // 2. Fetch pending events ordered by createdAt
        List<OutboxEventEntity> pending = outboxRepository.findByStatusOrderByCreatedAtAsc(
                OutboxStatus.PENDING, PageRequest.of(0, batchSize));

        int dispatched = 0;
        for (OutboxEventEntity e : pending) {
            // Atomic CAS claim to ensure concurrent instances don't duplicate dispatch
            int claimed = outboxRepository.claimEvent(e.getId(), OutboxStatus.IN_FLIGHT, OutboxStatus.PENDING, Instant.now());
            if (claimed != 1) {
                continue;
            }

            try {
                kafkaTemplate.send(e.getTopic(), e.getPartitionKey(), e.getPayload())
                        .whenComplete((result, ex) -> {
                            if (ex == null) {
                                outboxRepository.updateStatus(e.getId(), OutboxStatus.PUBLISHED, null, Instant.now());
                                log.info("Outbox event {} successfully published to topic {}", e.getId(), e.getTopic());
                            } else {
                                OutboxStatus nextStatus = (e.getRetryCount() + 1 >= maxRetries) ? OutboxStatus.FAILED : OutboxStatus.PENDING;
                                outboxRepository.recordAttemptFailure(e.getId(), nextStatus, ex.getMessage(), Instant.now());
                                log.warn("Kafka async publish failed for outbox event {}: {}", e.getId(), ex.getMessage());
                            }
                        });
                dispatched++;
            } catch (Exception ex) {
                OutboxStatus nextStatus = (e.getRetryCount() + 1 >= maxRetries) ? OutboxStatus.FAILED : OutboxStatus.PENDING;
                outboxRepository.recordAttemptFailure(e.getId(), nextStatus, ex.getMessage(), Instant.now());
                log.warn("Kafka immediate send failed for outbox event {}: {}", e.getId(), ex.getMessage());
            }
        }

        if (dispatched > 0) {
            log.info("Outbox poller dispatched {} events to Kafka", dispatched);
        }

        return dispatched;
    }
}

