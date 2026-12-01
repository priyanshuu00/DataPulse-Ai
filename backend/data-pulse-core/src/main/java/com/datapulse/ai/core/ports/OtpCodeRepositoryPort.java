package com.datapulse.ai.core.ports;

import com.datapulse.ai.core.domain.OtpCode;

import java.util.Optional;

public interface OtpCodeRepositoryPort {
    OtpCode save(OtpCode otpCode);
    Optional<OtpCode> findLatestUnusedByPhone(String phone);
}
