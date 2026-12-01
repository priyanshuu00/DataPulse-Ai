package com.datapulse.ai.infrastructure.repository;

import com.datapulse.ai.infrastructure.entity.OtpCodeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface SpringDataOtpCodeRepository extends JpaRepository<OtpCodeEntity, UUID> {
    Optional<OtpCodeEntity> findTopByPhoneAndUsedFalseOrderByCreatedAtDesc(String phone);
}
