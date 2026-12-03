package com.earhickenbick.gateway.inventory.service;

import com.earhickenbick.gateway.common.chaos.ChaosEngine;
import com.earhickenbick.gateway.common.contracts.InventorySnapshotDto;
import com.earhickenbick.gateway.common.contracts.StockReservationResponseDto;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class InventoryCatalogService {

    private record StockSeed(int quantity, String warehouse) {}
    private record ReservedEntry(String sku, int quantity, StockReservationResponseDto response) {}

    private static final Map<String, StockSeed> INITIAL_STOCK = Map.of(
            "SKU-KEYBOARD", new StockSeed(42, "US-EAST-1"),
            "SKU-MOUSE", new StockSeed(120, "US-EAST-1"),
            "SKU-MONITOR", new StockSeed(8, "US-WEST-2"),
            "SKU-HEADSET", new StockSeed(25, "US-EAST-1"),
            "SKU-WEBCAM", new StockSeed(15, "US-CENTRAL-1"),
            "SKU-DOCK", new StockSeed(0, "US-WEST-2")
    );

    private final Map<String, AtomicInteger> stock = new ConcurrentHashMap<>();
    private final Map<String, String> warehouses = new ConcurrentHashMap<>();
    private final Map<String, ReservedEntry> reservationsByKey = new ConcurrentHashMap<>();
    private final Object reservationLock = new Object();
    private final ChaosEngine chaosEngine;
    private final Clock clock;

    public InventoryCatalogService(ChaosEngine chaosEngine, Clock clock) {
        this.chaosEngine = chaosEngine;
        this.clock = clock;
        resetCatalog();
    }

    public void resetCatalog() {
        synchronized (reservationLock) {
            stock.clear();
            warehouses.clear();
            reservationsByKey.clear();
            INITIAL_STOCK.forEach((sku, seed) -> {
                stock.put(sku, new AtomicInteger(seed.quantity()));
                warehouses.put(sku, seed.warehouse());
            });
        }
    }

    public Optional<InventorySnapshotDto> findInventory(String rawSku) {
        String sku = validateSku(rawSku);
        chaosEngine.applyIfEnabled("findInventory:" + sku);
        AtomicInteger qty = stock.get(sku);
        if (qty == null) {
            return Optional.empty();
        }
        int available = qty.get();
        return Optional.of(new InventorySnapshotDto(
                sku,
                available,
                available > 0,
                warehouses.get(sku),
                clock.instant()
        ));
    }

    public Optional<StockReservationResponseDto> reserve(String rawSku, int quantity, String idempotencyKey) {
        String sku = validateSku(rawSku);
        if (quantity < 1 || quantity > 100) {
            throw new IllegalArgumentException("quantity must be between 1 and 100");
        }
        String cleanKey = (idempotencyKey == null || idempotencyKey.isBlank()) ? null : idempotencyKey.trim();
        chaosEngine.applyIfEnabled("reserve:" + sku);

        synchronized (reservationLock) {
            if (cleanKey != null) {
                ReservedEntry existing = reservationsByKey.get(cleanKey);
                if (existing != null) {
                    if (!existing.sku().equals(sku) || existing.quantity() != quantity) {
                        throw new IllegalStateException(
                                "Idempotency-Key already used for a different reservation payload");
                    }
                    return Optional.of(existing.response());
                }
            }
            AtomicInteger counter = stock.get(sku);
            if (counter == null) {
                return Optional.empty();
            }
            int remaining = counter.updateAndGet(current -> {
                if (current < quantity) {
                    throw new InsufficientStockException(sku, quantity, current);
                }
                return current - quantity;
            });
            StockReservationResponseDto response = new StockReservationResponseDto(
                    "res-" + UUID.randomUUID(),
                    sku,
                    quantity,
                    remaining,
                    warehouses.get(sku),
                    clock.instant()
            );
            if (cleanKey != null) {
                reservationsByKey.put(cleanKey, new ReservedEntry(sku, quantity, response));
            }
            return Optional.of(response);
        }
    }

    private String validateSku(String rawSku) {
        if (rawSku == null || rawSku.isBlank() || rawSku.indexOf('\0') >= 0 || rawSku.length() > 64) {
            throw new IllegalArgumentException("Invalid SKU format");
        }
        return rawSku.trim();
    }
}
