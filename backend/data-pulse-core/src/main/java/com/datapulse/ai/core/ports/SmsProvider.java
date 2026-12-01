package com.datapulse.ai.core.ports;

public interface SmsProvider {
    void sendOtp(String phone, String code);
}
