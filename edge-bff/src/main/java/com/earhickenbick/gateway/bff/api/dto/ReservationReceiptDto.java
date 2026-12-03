package com.earhickenbick.gateway.bff.api.dto;

import java.time.Instant;

public record ReservationReceiptDto(
        String reservationId,
        String sku,
        int quantity,
        long unitPriceCents,
        long totalPriceCents,
        String currency,
        String warehouse,
        int remainingQuantity,
        Instant createdAt
) {
}
