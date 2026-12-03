package com.earhickenbick.gateway.common.chaos;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public class AdminKeyGuard {

    public static final String HEADER_NAME = "X-Admin-Key";

    private final byte[] expectedKeyBytes;

    public AdminKeyGuard(String expectedApiKey) {
        this.expectedKeyBytes = (expectedApiKey == null || expectedApiKey.isBlank())
                ? new byte[0]
                : expectedApiKey.trim().getBytes(StandardCharsets.UTF_8);
    }

    public void verify(String providedKey) {
        if (expectedKeyBytes.length == 0) {
            throw new AdminUnauthorizedException(403, "Chaos admin endpoint is disabled (admin API key not configured)");
        }
        if (providedKey == null || providedKey.isBlank()) {
            throw new AdminUnauthorizedException(401, "Missing " + HEADER_NAME + " header");
        }
        byte[] providedBytes = providedKey.trim().getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedKeyBytes, providedBytes)) {
            throw new AdminUnauthorizedException(403, "Invalid " + HEADER_NAME + " header");
        }
    }
}
