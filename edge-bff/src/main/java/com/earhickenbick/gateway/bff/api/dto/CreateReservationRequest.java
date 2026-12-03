package com.earhickenbick.gateway.bff.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateReservationRequest(
        @NotBlank(message = "sku must not be blank")
        @Size(max = 64, message = "sku must be <= 64 characters")
        String sku,
        @Min(value = 1, message = "quantity must be >= 1")
        @Max(value = 100, message = "quantity must be <= 100")
        int quantity
) {
}
