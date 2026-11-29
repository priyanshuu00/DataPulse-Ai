package com.datapulse.ai.infrastructure.event;

/**
 * Thrown when an event envelope or payload fails JSON serialization prior to outbox persistence.
 */
public class EventSerializationException extends RuntimeException {

    public EventSerializationException(String message) {
        super(message);
    }

    public EventSerializationException(String message, Throwable cause) {
        super(message, cause);
    }
}

