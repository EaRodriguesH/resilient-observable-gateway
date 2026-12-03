package com.earhickenbick.gateway.bff.api.dto;

import java.util.Map;

public record ResilienceSummaryDto(
        Map<String, CircuitStateView> circuitBreakers,
        Map<String, BulkheadStateView> bulkheads
) {
    public record CircuitStateView(
            String state,
            float failureRate,
            int bufferedCalls,
            int failedCalls,
            long notPermittedCalls
    ) {}

    public record BulkheadStateView(
            int availableConcurrentCalls,
            int maxAllowedConcurrentCalls
    ) {}
}
