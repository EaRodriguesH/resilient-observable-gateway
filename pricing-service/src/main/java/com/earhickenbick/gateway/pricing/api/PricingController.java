package com.earhickenbick.gateway.pricing.api;

import com.earhickenbick.gateway.common.contracts.PriceQuoteDto;
import com.earhickenbick.gateway.pricing.service.PriceCatalogService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/prices")
public class PricingController {

    private final PriceCatalogService catalogService;

    public PricingController(PriceCatalogService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping("/{sku}")
    public ResponseEntity<?> getPrice(@PathVariable String sku) {
        return catalogService.findPrice(sku)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> {
                    ProblemDetail notFound = ProblemDetail.forStatusAndDetail(
                            HttpStatus.NOT_FOUND, "Price not found for SKU: " + sku);
                    notFound.setTitle("Price Not Found");
                    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(notFound);
                });
    }
}
