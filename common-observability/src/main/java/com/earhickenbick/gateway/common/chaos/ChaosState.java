package com.earhickenbick.gateway.common.chaos;

public record ChaosState(
        boolean enabled,
        long latencyMs,
        long latencyJitterMs,
        double failureRate,
        int failureStatus,
        int remainingForcedFailures
) {
    public static ChaosState disabled() {
        return new ChaosState(false, 0L, 0L, 0.0, 503, 0);
    }
}
