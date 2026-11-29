package com.datapulse.ai.shared.util;

import java.util.UUID;
import java.util.regex.Pattern;

public final class HeaderValidationUtils {

    private static final Pattern SAFE_ID_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]{1,64}$");

    private HeaderValidationUtils() {}

    /**
     * Validates an incoming tracking ID (e.g. X-Trace-ID or X-Correlation-ID).
     * If valid, returns the sanitized trimmed string.
     * If null, blank, or invalid (unsafe characters, control chars, excessive length), generates a new UUID.
     */
    public static String validateOrGenerateId(String id) {
        if (id == null || id.isBlank()) {
            return UUID.randomUUID().toString();
        }
        String trimmed = id.trim();
        try {
            return UUID.fromString(trimmed).toString();
        } catch (IllegalArgumentException ignored) {
            if (trimmed.length() <= 64 && SAFE_ID_PATTERN.matcher(trimmed).matches()) {
                return trimmed;
            }
            return UUID.randomUUID().toString();
        }
    }
}

