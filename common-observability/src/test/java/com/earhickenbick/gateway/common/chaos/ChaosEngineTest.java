package com.earhickenbick.gateway.common.chaos;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChaosEngineTest {

    @Test
    void doesNothingWhenDisabled() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AtomicLong slept = new AtomicLong(0);
        ChaosEngine engine = new ChaosEngine("test-svc", registry, () -> 0.0, slept::addAndGet);

        engine.applyIfEnabled("op");

        assertThat(slept.get()).isZero();
        assertThat(engine.currentState().enabled()).isFalse();
    }

    @Test
    void injectsConfiguredLatencyAndJitter() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AtomicLong slept = new AtomicLong(0);
        ChaosEngine engine = new ChaosEngine("test-svc", registry, () -> 0.5, slept::addAndGet);

        engine.update(new ChaosUpdateRequest(true, 100, 50, 0.0, 503, 0));
        engine.applyIfEnabled("op");

        assertThat(slept.get()).isEqualTo(125L);
        assertThat(registry.counter("chaos.injected.latency", "service", "test-svc").count())
                .isEqualTo(1.0);
    }

    @Test
    void consumesForcedFailuresBeforeSucceeding() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChaosEngine engine = new ChaosEngine("test-svc", registry, () -> 0.99, ms -> {});

        engine.update(new ChaosUpdateRequest(true, 0, 0, 0.0, 502, 2));

        assertThatThrownBy(() -> engine.applyIfEnabled("op"))
                .isInstanceOf(ChaosFaultException.class)
                .extracting("httpStatus").isEqualTo(502);
        assertThatThrownBy(() -> engine.applyIfEnabled("op"))
                .isInstanceOf(ChaosFaultException.class);

        engine.applyIfEnabled("op");
        assertThat(engine.currentState().remainingForcedFailures()).isZero();
        assertThat(registry.counter("chaos.injected.failures", "service", "test-svc", "status", "502").count())
                .isEqualTo(2.0);
    }

    @Test
    void failsRandomlyWhenRateMatches() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChaosEngine engine = new ChaosEngine("test-svc", registry, () -> 0.2, ms -> {});

        engine.update(new ChaosUpdateRequest(true, 0, 0, 0.5, 504, 0));

        assertThatThrownBy(() -> engine.applyIfEnabled("op"))
                .isInstanceOf(ChaosFaultException.class)
                .extracting("httpStatus").isEqualTo(504);
    }

    @Test
    void resetDisablesEngineAndClearsForcedFailures() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ChaosEngine engine = new ChaosEngine("test-svc", registry, () -> 0.0, ms -> {});

        engine.update(new ChaosUpdateRequest(true, 50, 0, 1.0, 503, 5));
        ChaosState afterReset = engine.reset();

        assertThat(afterReset.enabled()).isFalse();
        assertThat(afterReset.remainingForcedFailures()).isZero();
        engine.applyIfEnabled("op");
    }
}
