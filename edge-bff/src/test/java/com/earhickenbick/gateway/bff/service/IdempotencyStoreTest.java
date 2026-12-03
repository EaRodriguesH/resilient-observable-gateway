package com.earhickenbick.gateway.bff.service;

import com.earhickenbick.gateway.bff.api.dto.ReservationReceiptDto;
import com.earhickenbick.gateway.bff.config.GatewayProperties;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdempotencyStoreTest {

    private static GatewayProperties props(long ttlSeconds, int maxEntries) {
        return new GatewayProperties(
                null,
                null,
                new GatewayProperties.Idempotency(ttlSeconds, maxEntries),
                new GatewayProperties.Cache(300, 100)
        );
    }

    private static ReservationReceiptDto sampleReceipt(String id) {
        return new ReservationReceiptDto(
                id, "SKU-KEYBOARD", 2, 14990, 29980, "USD", "US-EAST-1", 40, Instant.parse("2026-12-03T12:00:00Z")
        );
    }

    @Test
    void rejectsBlankOrInvalidKeys() {
        IdempotencyStore store = new IdempotencyStore(props(60, 10), Clock.systemUTC());

        assertThatThrownBy(() -> store.validateKey("  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.validateKey("key\nwith-newline"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.validateKey("k".repeat(129)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void replaysCachedResultForSameKeyAndPayload() {
        IdempotencyStore store = new IdempotencyStore(props(60, 10), Clock.systemUTC());
        AtomicInteger calls = new AtomicInteger(0);
        String hash = store.hashRequest("SKU-KEYBOARD", 2);

        IdempotencyStore.ExecutionResult first = store.execute("idem-1", hash, () -> {
            calls.incrementAndGet();
            return sampleReceipt("res-1");
        });
        IdempotencyStore.ExecutionResult second = store.execute("idem-1", hash, () -> {
            calls.incrementAndGet();
            return sampleReceipt("res-2");
        });

        assertThat(calls.get()).isEqualTo(1);
        assertThat(first.replayed()).isFalse();
        assertThat(second.replayed()).isTrue();
        assertThat(second.receipt().reservationId()).isEqualTo("res-1");
    }

    @Test
    void throwsConflictWhenSameKeyUsedWithDifferentPayload() {
        IdempotencyStore store = new IdempotencyStore(props(60, 10), Clock.systemUTC());
        String hashA = store.hashRequest("SKU-KEYBOARD", 2);
        String hashB = store.hashRequest("SKU-KEYBOARD", 3);

        store.execute("idem-2", hashA, () -> sampleReceipt("res-1"));

        assertThatThrownBy(() -> store.execute("idem-2", hashB, () -> sampleReceipt("res-2")))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void doesNotPersistWhenActionFails() {
        IdempotencyStore store = new IdempotencyStore(props(60, 10), Clock.systemUTC());
        String hash = store.hashRequest("SKU-KEYBOARD", 2);

        assertThatThrownBy(() -> store.execute("idem-3", hash, () -> {
            throw new IllegalStateException("transient failure");
        })).isInstanceOf(IllegalStateException.class);

        IdempotencyStore.ExecutionResult retry = store.execute("idem-3", hash, () -> sampleReceipt("res-ok"));
        assertThat(retry.replayed()).isFalse();
        assertThat(retry.receipt().reservationId()).isEqualTo("res-ok");
    }

    @Test
    void expiresRecordsAfterTtl() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-03T12:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        IdempotencyStore store = new IdempotencyStore(props(10, 10), mutableClock);
        String hash = store.hashRequest("SKU-MOUSE", 1);

        store.execute("idem-ttl", hash, () -> sampleReceipt("res-old"));
        now.set(now.get().plusSeconds(11));

        IdempotencyStore.ExecutionResult fresh = store.execute("idem-ttl", hash, () -> sampleReceipt("res-new"));
        assertThat(fresh.replayed()).isFalse();
        assertThat(fresh.receipt().reservationId()).isEqualTo("res-new");
    }

    @Test
    void evictsOldestEntryWhenMaxEntriesExceeded() {
        IdempotencyStore store = new IdempotencyStore(props(60, 2), Clock.systemUTC());
        String hash = store.hashRequest("SKU-MOUSE", 1);

        store.execute("k1", hash, () -> sampleReceipt("res-1"));
        store.execute("k2", hash, () -> sampleReceipt("res-2"));
        store.execute("k3", hash, () -> sampleReceipt("res-3"));

        IdempotencyStore.ExecutionResult rerunK1 = store.execute("k1", hash, () -> sampleReceipt("res-1b"));
        assertThat(rerunK1.replayed()).isFalse();
        assertThat(rerunK1.receipt().reservationId()).isEqualTo("res-1b");
    }

    @Test
    void serializesConcurrentCallsAfterFirstFailureWithoutDuplicateExecution() throws Exception {
        IdempotencyStore store = new IdempotencyStore(props(60, 100), Clock.systemUTC());
        String hash = store.hashRequest("SKU-KEYBOARD", 2);
        int threads = 16;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger inFlight = new AtomicInteger(0);
        AtomicInteger maxConcurrent = new AtomicInteger(0);
        AtomicInteger attempts = new AtomicInteger(0);
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger failures = new AtomicInteger(0);
        AtomicInteger replays = new AtomicInteger(0);

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        IdempotencyStore.ExecutionResult res = store.execute("race-key", hash, () -> {
                            int active = inFlight.incrementAndGet();
                            maxConcurrent.accumulateAndGet(active, Math::max);
                            try {
                                Thread.sleep(25);
                                int attempt = attempts.incrementAndGet();
                                if (attempt == 1) {
                                    throw new IllegalStateException("first attempt fails");
                                }
                                return sampleReceipt("res-winner");
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException(ex);
                            } finally {
                                inFlight.decrementAndGet();
                            }
                        });
                        if (res.replayed()) {
                            replays.incrementAndGet();
                        } else {
                            successes.incrementAndGet();
                        }
                    } catch (IllegalStateException ex) {
                        failures.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(maxConcurrent.get()).isEqualTo(1);
        assertThat(attempts.get()).isEqualTo(2);
        assertThat(failures.get()).isEqualTo(1);
        assertThat(successes.get()).isEqualTo(1);
        assertThat(replays.get()).isEqualTo(threads - 2);
    }
}
