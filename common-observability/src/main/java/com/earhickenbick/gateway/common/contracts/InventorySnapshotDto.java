package com.earhickenbick.gateway.common.contracts;

import java.time.Instant;

public record InventorySnapshotDto(
        String sku,
        int availableQuantity,
        boolean inStock,
        String warehouse,
        Instant updatedAt
) {
}
