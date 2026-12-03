package com.earhickenbick.gateway.common.chaos;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public record ChaosUpdateRequest(
        boolean enabled,
        @Min(value = 0, message = "latencyMs must be >= 0")
        @Max(value = 15000, message = "latencyMs must be <= 15000")
        long latencyMs,
        @Min(value = 0, message = "latencyJitterMs must be >= 0")
        @Max(value = 5000, message = "latencyJitterMs must be <= 5000")
        long latencyJitterMs,
        @DecimalMin(value = "0.0", message = "failureRate must be >= 0.0")
        @DecimalMax(value = "1.0", message = "failureRate must be <= 1.0")
        double failureRate,
        @Min(value = 500, message = "failureStatus must be between 500 and 504")
        @Max(value = 504, message = "failureStatus must be between 500 and 504")
        int failureStatus,
        @Min(value = 0, message = "forceNextFailures must be >= 0")
        @Max(value = 1000, message = "forceNextFailures must be <= 1000")
        int forceNextFailures
) {
}
