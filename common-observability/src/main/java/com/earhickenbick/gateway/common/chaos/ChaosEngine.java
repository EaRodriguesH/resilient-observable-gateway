package com.earhickenbick.gateway.common.chaos;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.DoubleSupplier;
import java.util.function.LongConsumer;

public class ChaosEngine {

    private static final Logger log = LoggerFactory.getLogger(ChaosEngine.class);

    private final String serviceName;
    private final MeterRegistry meterRegistry;
    private final DoubleSupplier randomDouble;
    private final LongConsumer sleeper;
    private final AtomicReference<ChaosConfigSnapshot> config = new AtomicReference<>(ChaosConfigSnapshot.disabled());
    private final AtomicInteger forcedFailuresRemaining = new AtomicInteger(0);

    private record ChaosConfigSnapshot(
            boolean enabled,
            long latencyMs,
            long latencyJitterMs,
            double failureRate,
            int failureStatus
    ) {
        static ChaosConfigSnapshot disabled() {
            return new ChaosConfigSnapshot(false, 0L, 0L, 0.0, 503);
        }
    }

    public ChaosEngine(String serviceName, MeterRegistry meterRegistry) {
        this(
                serviceName,
                meterRegistry,
                () -> ThreadLocalRandom.current().nextDouble(),
                ChaosEngine::sleepQuietly
        );
    }

    ChaosEngine(
            String serviceName,
            MeterRegistry meterRegistry,
            DoubleSupplier randomDouble,
            LongConsumer sleeper
    ) {
        this.serviceName = serviceName;
        this.meterRegistry = meterRegistry;
        this.randomDouble = randomDouble;
        this.sleeper = sleeper;
    }

    public ChaosState update(ChaosUpdateRequest request) {
        if (request.latencyMs() < 0 || request.latencyJitterMs() < 0) {
            throw new IllegalArgumentException("Latency values must be non-negative");
        }
        if (request.failureRate() < 0.0 || request.failureRate() > 1.0) {
            throw new IllegalArgumentException("failureRate must be between 0.0 and 1.0");
        }
        if (request.failureStatus() < 500 || request.failureStatus() > 504) {
            throw new IllegalArgumentException("failureStatus must be between 500 and 504");
        }
        if (request.forceNextFailures() < 0) {
            throw new IllegalArgumentException("forceNextFailures must be non-negative");
        }

        config.set(new ChaosConfigSnapshot(
                request.enabled(),
                request.latencyMs(),
                request.latencyJitterMs(),
                request.failureRate(),
                request.failureStatus()
        ));
        forcedFailuresRemaining.set(request.forceNextFailures());
        ChaosState current = currentState();
        log.info("Chaos config updated for service={}: {}", serviceName, current);
        return current;
    }

    public ChaosState reset() {
        config.set(ChaosConfigSnapshot.disabled());
        forcedFailuresRemaining.set(0);
        ChaosState current = currentState();
        log.info("Chaos config reset for service={}", serviceName);
        return current;
    }

    public ChaosState currentState() {
        ChaosConfigSnapshot snap = config.get();
        return new ChaosState(
                snap.enabled(),
                snap.latencyMs(),
                snap.latencyJitterMs(),
                snap.failureRate(),
                snap.failureStatus(),
                Math.max(0, forcedFailuresRemaining.get())
        );
    }

    public void applyIfEnabled(String operation) {
        ChaosConfigSnapshot snap = config.get();
        if (!snap.enabled()) {
            return;
        }

        long delayMs = computeDelayMs(snap);
        if (delayMs > 0) {
            meterRegistry.counter("chaos.injected.latency", "service", serviceName).increment();
            log.info("Injecting {}ms latency on service={} operation={}", delayMs, serviceName, operation);
            sleeper.accept(delayMs);
        }

        if (consumeForcedFailure() || shouldFailRandomly(snap.failureRate())) {
            meterRegistry.counter("chaos.injected.failures", "service", serviceName,
                    "status", String.valueOf(snap.failureStatus())).increment();
            log.warn("Injecting HTTP {} fault on service={} operation={}",
                    snap.failureStatus(), serviceName, operation);
            throw new ChaosFaultException(
                    snap.failureStatus(),
                    "Injected chaos fault (" + snap.failureStatus() + ") in " + serviceName
            );
        }
    }

    private long computeDelayMs(ChaosConfigSnapshot snap) {
        long jitter = snap.latencyJitterMs() > 0
                ? (long) Math.floor(randomDouble.getAsDouble() * (snap.latencyJitterMs() + 1))
                : 0L;
        return snap.latencyMs() + jitter;
    }

    private boolean consumeForcedFailure() {
        while (true) {
            int current = forcedFailuresRemaining.get();
            if (current <= 0) {
                return false;
            }
            if (forcedFailuresRemaining.compareAndSet(current, current - 1)) {
                return true;
            }
        }
    }

    private boolean shouldFailRandomly(double rate) {
        if (rate <= 0.0) {
            return false;
        }
        if (rate >= 1.0) {
            return true;
        }
        return randomDouble.getAsDouble() < rate;
    }

    private static void sleepQuietly(long delayMs) {
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ChaosFaultException(503, "Interrupted during injected chaos latency");
        }
    }
}
