package com.earhickenbick.gateway.common.correlation;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CorrelationHeadersTest {

    @Test
    void generatesUuidWhenNullOrBlank() {
        String id = CorrelationHeaders.sanitizeOrGenerate(null);
        assertThat(id).isNotBlank().hasSize(36);
    }

    @Test
    void stripsControlAndUnsafeCharacters() {
        String sanitized = CorrelationHeaders.sanitizeOrGenerate("req-123\r\n<script>alert(1)</script>");
        assertThat(sanitized).isEqualTo("req-123scriptalert1script");
    }

    @Test
    void truncatesToMaxLength64() {
        String longId = "a".repeat(120);
        assertThat(CorrelationHeaders.sanitizeOrGenerate(longId)).hasSize(64);
    }
}
