package com.earhickenbick.gateway.common.correlation;

import java.util.UUID;

public final class CorrelationHeaders {

    public static final String HEADER_NAME = "X-Correlation-Id";
    public static final String MDC_KEY = "correlationId";
    private static final int MAX_LENGTH = 64;

    private CorrelationHeaders() {
    }

    public static String sanitizeOrGenerate(String raw) {
        if (raw == null) {
            return UUID.randomUUID().toString();
        }
        StringBuilder clean = new StringBuilder(Math.min(raw.length(), MAX_LENGTH));
        for (int i = 0; i < raw.length() && clean.length() < MAX_LENGTH; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.') {
                clean.append(c);
            }
        }
        return clean.isEmpty() ? UUID.randomUUID().toString() : clean.toString();
    }
}
