package com.earhickenbick.gateway.common.contracts;

import java.time.Instant;

public record PriceQuoteDto(
        String sku,
        long unitPriceCents,
        String currency,
        Instant updatedAt
) {
}
