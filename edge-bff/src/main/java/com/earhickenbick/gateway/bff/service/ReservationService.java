package com.earhickenbick.gateway.bff.service;

import com.earhickenbick.gateway.bff.api.dto.CreateReservationRequest;
import com.earhickenbick.gateway.bff.api.dto.ReservationReceiptDto;
import com.earhickenbick.gateway.bff.client.InventoryClient;
import com.earhickenbick.gateway.bff.client.PricingClient;
import com.earhickenbick.gateway.common.contracts.PriceQuoteDto;
import com.earhickenbick.gateway.common.contracts.StockReservationResponseDto;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

@Service
public class ReservationService {

    private final PricingClient pricingClient;
    private final InventoryClient inventoryClient;
    private final IdempotencyStore idempotencyStore;
    private final MeterRegistry meterRegistry;

    public ReservationService(
            PricingClient pricingClient,
            InventoryClient inventoryClient,
            IdempotencyStore idempotencyStore,
            MeterRegistry meterRegistry
    ) {
        this.pricingClient = pricingClient;
        this.inventoryClient = inventoryClient;
        this.idempotencyStore = idempotencyStore;
        this.meterRegistry = meterRegistry;
    }

    public IdempotencyStore.ExecutionResult createReservation(String rawKey, CreateReservationRequest request) {
        String key = idempotencyStore.validateKey(rawKey);
        String sku = CatalogAggregationService.validateSku(request.sku());
        int quantity = request.quantity();
        String hash = idempotencyStore.hashRequest(sku, quantity);

        IdempotencyStore.ExecutionResult result = idempotencyStore.execute(key, hash, () -> {
            PriceQuoteDto price = pricingClient.fetchPrice(sku);
            StockReservationResponseDto reserved = inventoryClient.reserveStock(sku, quantity, key);
            long totalCents = Math.multiplyExact(price.unitPriceCents(), quantity);
            return new ReservationReceiptDto(
                    reserved.reservationId(),
                    sku,
                    reserved.reservedQuantity(),
                    price.unitPriceCents(),
                    totalCents,
                    price.currency(),
                    reserved.warehouse(),
                    reserved.remainingQuantity(),
                    reserved.reservedAt()
            );
        });

        meterRegistry.counter("gateway.reservations.requests",
                "outcome", result.replayed() ? "replayed" : "created").increment();
        return result;
    }
}
