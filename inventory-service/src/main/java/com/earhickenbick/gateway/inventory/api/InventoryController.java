package com.earhickenbick.gateway.inventory.api;

import com.earhickenbick.gateway.common.contracts.StockReservationRequestDto;
import com.earhickenbick.gateway.inventory.service.InventoryCatalogService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryController {

    private final InventoryCatalogService catalogService;

    public InventoryController(InventoryCatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping("/{sku}")
    public ResponseEntity<?> getInventory(@PathVariable String sku) {
        return catalogService.findInventory(sku)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> notFound(sku));
    }

    @PostMapping("/{sku}/reserve")
    public ResponseEntity<?> reserve(
            @PathVariable String sku,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody StockReservationRequestDto request) {
        return catalogService.reserve(sku, request.quantity(), idempotencyKey)
                .<ResponseEntity<?>>map(res -> ResponseEntity.status(HttpStatus.CREATED).body(res))
                .orElseGet(() -> notFound(sku));
    }

    private ResponseEntity<ProblemDetail> notFound(String sku) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                HttpStatus.NOT_FOUND, "Inventory not found for SKU: " + sku);
        detail.setTitle("Inventory Not Found");
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(detail);
    }
}
