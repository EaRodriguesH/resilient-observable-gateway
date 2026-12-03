package com.earhickenbick.gateway.pricing.service;

import com.earhickenbick.gateway.common.chaos.ChaosEngine;
import com.earhickenbick.gateway.common.contracts.PriceQuoteDto;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;

@Service
public class PriceCatalogService {

    private static final Map<String, Long> CATALOG_CENTS = Map.of(
            "SKU-KEYBOARD", 14990L,
            "SKU-MOUSE", 5990L,
            "SKU-MONITOR", 89900L,
            "SKU-HEADSET", 24900L,
            "SKU-WEBCAM", 19950L,
            "SKU-DOCK", 32900L
    );

    private final ChaosEngine chaosEngine;
    private final Clock clock;

    public PriceCatalogService(ChaosEngine chaosEngine, Clock clock) {
        this.chaosEngine = chaosEngine;
        this.clock = clock;
    }

    public Optional<PriceQuoteDto> findPrice(String rawSku) {
        String sku = validateSku(rawSku);
        chaosEngine.applyIfEnabled("findPrice:" + sku);
        Long cents = CATALOG_CENTS.get(sku);
        if (cents == null) {
            return Optional.empty();
        }
        return Optional.of(new PriceQuoteDto(sku, cents, "USD", clock.instant()));
    }

    private String validateSku(String rawSku) {
        if (rawSku == null || rawSku.isBlank() || rawSku.indexOf('\0') >= 0 || rawSku.length() > 64) {
            throw new IllegalArgumentException("Invalid SKU format");
        }
        return rawSku.trim();
    }
}
