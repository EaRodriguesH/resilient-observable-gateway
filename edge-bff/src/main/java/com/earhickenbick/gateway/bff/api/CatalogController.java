package com.earhickenbick.gateway.bff.api;

import com.earhickenbick.gateway.bff.api.dto.CatalogProductViewDto;
import com.earhickenbick.gateway.bff.service.CatalogAggregationService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/catalog")
public class CatalogController {

    private final CatalogAggregationService catalogService;

    public CatalogController(CatalogAggregationService catalogService) {
        this.catalogService = catalogService;
    }

    @GetMapping("/{sku}")
    public ResponseEntity<CatalogProductViewDto> getProduct(@PathVariable String sku) {
        CatalogProductViewDto view = catalogService.getProductView(sku);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (view.degraded()) {
            response.header("X-Gateway-Degraded", "true");
        }
        return response.body(view);
    }
}
