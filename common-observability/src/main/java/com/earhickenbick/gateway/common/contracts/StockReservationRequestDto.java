package com.earhickenbick.gateway.common.contracts;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public record StockReservationRequestDto(
        @Min(value = 1, message = "quantity must be >= 1")
        @Max(value = 100, message = "quantity must be <= 100")
        int quantity
) {
}
