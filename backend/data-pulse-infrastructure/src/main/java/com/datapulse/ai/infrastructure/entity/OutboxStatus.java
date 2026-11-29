package com.datapulse.ai.infrastructure.entity;

public enum OutboxStatus {
    PENDING,
    IN_FLIGHT,
    PUBLISHED,
    FAILED
}

