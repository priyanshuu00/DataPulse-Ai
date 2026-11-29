package com.datapulse.ai.infrastructure.repository;

import com.datapulse.ai.infrastructure.entity.OutboxEventEntity;
import com.datapulse.ai.infrastructure.entity.OutboxStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public interface SpringDataOutboxEventRepository extends JpaRepository<OutboxEventEntity, UUID> {

    List<OutboxEventEntity> findByStatusOrderByCreatedAtAsc(OutboxStatus status, Pageable pageable);

    List<OutboxEventEntity> findByStatusAndLastAttemptAtBefore(OutboxStatus status, Instant before, Pageable pageable);

    List<OutboxEventEntity> findByAggregateIdOrderByCreatedAtDesc(UUID aggregateId);

    long countByStatus(OutboxStatus status);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "UPDATE outbox_events SET status = :newStatus, last_attempt_at = :now, updated_at = :now " +
           "WHERE id = :id AND status = :expectedStatus", nativeQuery = true)
    int claimEventRaw(@Param("id") UUID id,
                      @Param("newStatus") String newStatus,
                      @Param("expectedStatus") String expectedStatus,
                      @Param("now") Instant now);

    default int claimEvent(UUID id, OutboxStatus newStatus, OutboxStatus expectedStatus, Instant now) {
        return claimEventRaw(id,
                newStatus != null ? newStatus.name() : null,
                expectedStatus != null ? expectedStatus.name() : null,
                now);
    }

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "UPDATE outbox_events SET status = :status, last_error = :error, updated_at = :now " +
           "WHERE id = :id", nativeQuery = true)
    int updateStatusRaw(@Param("id") UUID id,
                        @Param("status") String status,
                        @Param("error") String error,
                        @Param("now") Instant now);

    default int updateStatus(UUID id, OutboxStatus status, String error, Instant now) {
        return updateStatusRaw(id, status != null ? status.name() : null, error, now);
    }

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "UPDATE outbox_events SET status = :status, retry_count = retry_count + 1, " +
           "last_error = :error, last_attempt_at = :now, updated_at = :now WHERE id = :id", nativeQuery = true)
    int recordAttemptFailureRaw(@Param("id") UUID id,
                                @Param("status") String status,
                                @Param("error") String error,
                                @Param("now") Instant now);

    default int recordAttemptFailure(UUID id, OutboxStatus status, String error, Instant now) {
        return recordAttemptFailureRaw(id, status != null ? status.name() : null, error, now);
    }
}
