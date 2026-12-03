package com.earhickenbick.gateway.common.contracts;

import java.time.Instant;

public record StockReservationResponseDto(
        String reservationId,
        String sku,
        int reservedQuantity,
        int remainingQuantity,
        String warehouse,
        Instant reservedAt
) {
}
