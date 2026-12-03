package com.earhickenbick.gateway.bff.api.dto;

import java.time.Instant;
import java.util.List;

public record CatalogProductViewDto(
        String sku,
        Long unitPriceCents,
        String currency,
        String priceStatus,
        Integer availableQuantity,
        Boolean inStock,
        String warehouse,
        String inventoryStatus,
        boolean degraded,
        List<String> degradedReasons,
        Instant evaluatedAt
) {
}
