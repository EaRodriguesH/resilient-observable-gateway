package com.earhickenbick.gateway.bff.client;

import com.earhickenbick.gateway.common.contracts.InventorySnapshotDto;
import com.earhickenbick.gateway.common.contracts.StockReservationRequestDto;
import com.earhickenbick.gateway.common.contracts.StockReservationResponseDto;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class InventoryClient {

    private static final String DOWNSTREAM = "inventory";

    private final RestClient restClient;
    private final ResilientExecutor resilientExecutor;

    public InventoryClient(
            @Qualifier("inventoryRestClient") RestClient restClient,
            ResilientExecutor resilientExecutor
    ) {
        this.restClient = restClient;
        this.resilientExecutor = resilientExecutor;
    }

    public InventorySnapshotDto fetchInventory(String sku) {
        return resilientExecutor.executeRead(DOWNSTREAM, () -> callGetInventory(sku));
    }

    public StockReservationResponseDto reserveStock(String sku, int quantity, String idempotencyKey) {
        return resilientExecutor.executeWrite(DOWNSTREAM, () -> callReserve(sku, quantity, idempotencyKey));
    }

    private InventorySnapshotDto callGetInventory(String sku) {
        try {
            InventorySnapshotDto snapshot = restClient.get()
                    .uri("/api/v1/inventory/{sku}", sku)
                    .retrieve()
                    .body(InventorySnapshotDto.class);
            if (snapshot == null) {
                throw new DownstreamUnavailableException(DOWNSTREAM, "EMPTY_BODY",
                        "Empty response body from inventory-service");
            }
            return snapshot;
        } catch (RestClientResponseException ex) {
            throw translateHttpError(ex, sku);
        } catch (RestClientException ex) {
            throw new DownstreamUnavailableException(
                    DOWNSTREAM,
                    "NETWORK_ERROR",
                    "Failed to reach inventory-service: " + ex.getMessage(),
                    ex
            );
        }
    }

    private StockReservationResponseDto callReserve(String sku, int quantity, String idempotencyKey) {
        try {
            StockReservationResponseDto reservation = restClient.post()
                    .uri("/api/v1/inventory/{sku}/reserve", sku)
                    .header("Idempotency-Key", idempotencyKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new StockReservationRequestDto(quantity))
                    .retrieve()
                    .body(StockReservationResponseDto.class);
            if (reservation == null) {
                throw new DownstreamUnavailableException(DOWNSTREAM, "EMPTY_BODY",
                        "Empty reservation response from inventory-service");
            }
            return reservation;
        } catch (RestClientResponseException ex) {
            throw translateHttpError(ex, sku);
        } catch (RestClientException ex) {
            throw new DownstreamUnavailableException(
                    DOWNSTREAM,
                    "NETWORK_ERROR",
                    "Failed to reach inventory-service: " + ex.getMessage(),
                    ex
            );
        }
    }

    private RuntimeException translateHttpError(RestClientResponseException ex, String sku) {
        HttpStatusCode status = ex.getStatusCode();
        if (status.value() == 404) {
            return new DownstreamNotFoundException(DOWNSTREAM, "Inventory not found for SKU: " + sku);
        }
        if (status.value() == 409) {
            return new DownstreamConflictException(DOWNSTREAM, "Insufficient stock for SKU: " + sku);
        }
        return new DownstreamUnavailableException(
                DOWNSTREAM,
                "HTTP_" + status.value(),
                "inventory-service returned HTTP " + status.value(),
                ex
        );
    }
}
