package com.earhickenbick.gateway.bff.service;

import com.earhickenbick.gateway.bff.config.GatewayProperties;
import com.earhickenbick.gateway.common.contracts.PriceQuoteDto;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class StalePriceCacheTest {

    private static GatewayProperties props(long ttlSeconds, int maxEntries) {
        return new GatewayProperties(
                null,
                null,
                new GatewayProperties.Idempotency(60, 100),
                new GatewayProperties.Cache(ttlSeconds, maxEntries)
        );
    }

    @Test
    void storesAndRetrievesQuoteBeforeTtl() {
        StalePriceCache cache = new StalePriceCache(props(60, 10), Clock.systemUTC());
        PriceQuoteDto quote = new PriceQuoteDto("SKU-KEYBOARD", 14990, "USD", Instant.now());

        cache.put(quote);

        assertThat(cache.get("SKU-KEYBOARD")).contains(quote);
    }

    @Test
    void evictsQuoteAfterTtlExpires() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-03T12:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        StalePriceCache cache = new StalePriceCache(props(30, 10), mutableClock);
        cache.put(new PriceQuoteDto("SKU-MOUSE", 5990, "USD", now.get()));

        now.set(now.get().plusSeconds(31));

        assertThat(cache.get("SKU-MOUSE")).isEmpty();
    }

    @Test
    void respectsMaxEntriesCapacity() {
        StalePriceCache cache = new StalePriceCache(props(60, 2), Clock.systemUTC());
        Instant t = Instant.now();

        cache.put(new PriceQuoteDto("SKU-1", 100, "USD", t));
        cache.put(new PriceQuoteDto("SKU-2", 200, "USD", t));
        cache.put(new PriceQuoteDto("SKU-3", 300, "USD", t));

        assertThat(cache.get("SKU-1")).isEmpty();
        assertThat(cache.get("SKU-2")).isPresent();
        assertThat(cache.get("SKU-3")).isPresent();
    }
}
