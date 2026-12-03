package com.earhickenbick.gateway.bff.service;

import com.earhickenbick.gateway.bff.config.GatewayProperties;
import com.earhickenbick.gateway.common.contracts.PriceQuoteDto;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Component
public class StalePriceCache {

    private record Entry(PriceQuoteDto quote, Instant expiresAt) {}

    private final Map<String, Entry> entries = new LinkedHashMap<>(64, 0.75f, true);
    private final Clock clock;
    private final long ttlSeconds;
    private final int maxEntries;

    public StalePriceCache(GatewayProperties props, Clock clock) {
        this.clock = clock;
        this.ttlSeconds = props.cache().priceTtlSeconds();
        this.maxEntries = Math.max(1, props.cache().maxEntries());
    }

    public synchronized void put(PriceQuoteDto quote) {
        Instant now = clock.instant();
        evictExpired(now);
        entries.put(quote.sku(), new Entry(quote, now.plusSeconds(ttlSeconds)));
        while (entries.size() > maxEntries) {
            Iterator<String> it = entries.keySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }

    public synchronized Optional<PriceQuoteDto> get(String sku) {
        Entry entry = entries.get(sku);
        if (entry == null) {
            return Optional.empty();
        }
        if (clock.instant().isAfter(entry.expiresAt())) {
            entries.remove(sku);
            return Optional.empty();
        }
        return Optional.of(entry.quote());
    }

    public synchronized void clear() {
        entries.clear();
    }

    private void evictExpired(Instant now) {
        entries.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt()));
    }
}
