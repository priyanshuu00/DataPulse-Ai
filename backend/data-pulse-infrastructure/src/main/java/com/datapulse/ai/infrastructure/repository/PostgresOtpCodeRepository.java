package com.datapulse.ai.infrastructure.repository;

import com.datapulse.ai.core.domain.OtpCode;
import com.datapulse.ai.core.ports.OtpCodeRepositoryPort;
import com.datapulse.ai.infrastructure.entity.OtpCodeEntity;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class PostgresOtpCodeRepository implements OtpCodeRepositoryPort {

    private final SpringDataOtpCodeRepository repository;

    public PostgresOtpCodeRepository(SpringDataOtpCodeRepository repository) {
        this.repository = repository;
    }

    @Override
    public OtpCode save(OtpCode otpCode) {
        OtpCodeEntity entity = new OtpCodeEntity();
        entity.setId(otpCode.id());
        entity.setPhone(otpCode.phone());
        entity.setCodeHash(otpCode.codeHash());
        entity.setExpiresAt(otpCode.expiresAt());
        entity.setUsed(otpCode.used());
        entity.setCreatedAt(otpCode.createdAt());
        OtpCodeEntity saved = repository.save(entity);
        return new OtpCode(saved.getId(), saved.getPhone(), saved.getCodeHash(),
                saved.getExpiresAt(), saved.isUsed(), saved.getCreatedAt());
    }

    @Override
    public Optional<OtpCode> findLatestUnusedByPhone(String phone) {
        return repository.findTopByPhoneAndUsedFalseOrderByCreatedAtDesc(phone)
                .map(entity -> new OtpCode(entity.getId(), entity.getPhone(), entity.getCodeHash(),
                        entity.getExpiresAt(), entity.isUsed(), entity.getCreatedAt()));
    }
}
