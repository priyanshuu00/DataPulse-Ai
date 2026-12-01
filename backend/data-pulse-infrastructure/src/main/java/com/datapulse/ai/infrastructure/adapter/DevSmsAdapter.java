package com.datapulse.ai.infrastructure.adapter;

import com.datapulse.ai.core.ports.SmsProvider;
import com.datapulse.ai.shared.exception.ServiceUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Standalone/dev SMS adapter: logs the OTP instead of sending it.
 * In any other environment it refuses, so OTPs are never leaked to production logs.
 */
@Component
public class DevSmsAdapter implements SmsProvider {

    private static final Logger log = LoggerFactory.getLogger(DevSmsAdapter.class);
    private static final Set<String> DEV_ENVIRONMENTS = Set.of("local", "dev", "development", "test");

    private final boolean devMode;

    public DevSmsAdapter(@Value("${APP_ENV:local}") String appEnv) {
        this.devMode = appEnv == null || DEV_ENVIRONMENTS.contains(appEnv.trim().toLowerCase());
    }

    @Override
    public void sendOtp(String phone, String code) {
        if (!devMode) {
            throw new ServiceUnavailableException("No SMS provider is configured for this environment");
        }
        log.info("[DEV SMS] OTP for {} is {} (valid for 5 minutes)", phone, code);
    }
}
