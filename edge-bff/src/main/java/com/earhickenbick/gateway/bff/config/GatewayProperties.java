package com.earhickenbick.gateway.bff.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway")
public record GatewayProperties(
        Downstreams downstreams,
        Resilience resilience,
        Idempotency idempotency,
        Cache cache
) {
    public record Downstreams(Endpoint pricing, Endpoint inventory) {}

    public record Endpoint(String baseUrl, int connectTimeoutMs, int readTimeoutMs) {}

    public record Resilience(
            long timeoutMs,
            CircuitBreakerProps circuitBreaker,
            RetryProps retry,
            BulkheadProps bulkhead
    ) {}

    public record CircuitBreakerProps(
            int slidingWindowSize,
            int minimumNumberOfCalls,
            float failureRateThreshold,
            long waitDurationOpenMs,
            int permittedHalfOpenCalls
    ) {}

    public record RetryProps(
            int maxAttempts,
            long initialIntervalMs,
            double multiplier,
            double randomizationFactor
    ) {}

    public record BulkheadProps(
            int maxConcurrentCalls,
            long maxWaitDurationMs
    ) {}

    public record Idempotency(long ttlSeconds, int maxEntries) {}

    public record Cache(long priceTtlSeconds, int maxEntries) {}
}
