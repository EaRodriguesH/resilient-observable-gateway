package com.earhickenbick.gateway.inventory.api;

import com.earhickenbick.gateway.common.chaos.AdminKeyGuard;
import com.earhickenbick.gateway.common.chaos.ChaosEngine;
import com.earhickenbick.gateway.common.correlation.CorrelationHeaders;
import com.earhickenbick.gateway.inventory.service.InventoryCatalogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "chaos.admin.api-key=inv-secret")
class InventoryControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ChaosEngine chaosEngine;

    @Autowired
    private InventoryCatalogService catalogService;

    @BeforeEach
    void resetState() {
        chaosEngine.reset();
        catalogService.resetCatalog();
    }

    @Test
    void returnsInventorySnapshotAndPropagatesCorrelationId() throws Exception {
        mockMvc.perform(get("/api/v1/inventory/SKU-KEYBOARD")
                        .header(CorrelationHeaders.HEADER_NAME, "corr-inv-01"))
                .andExpect(status().isOk())
                .andExpect(header().string(CorrelationHeaders.HEADER_NAME, "corr-inv-01"))
                .andExpect(jsonPath("$.sku").value("SKU-KEYBOARD"))
                .andExpect(jsonPath("$.availableQuantity").value(42))
                .andExpect(jsonPath("$.inStock").value(true));
    }

    @Test
    void returns404ForUnknownSku() throws Exception {
        mockMvc.perform(get("/api/v1/inventory/SKU-MISSING"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Inventory Not Found"));
    }

    @Test
    void reservesStockAndDecrementsAvailableQuantity() throws Exception {
        mockMvc.perform(post("/api/v1/inventory/SKU-MONITOR/reserve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quantity\": 3}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sku").value("SKU-MONITOR"))
                .andExpect(jsonPath("$.reservedQuantity").value(3))
                .andExpect(jsonPath("$.remainingQuantity").value(5));

        mockMvc.perform(get("/api/v1/inventory/SKU-MONITOR"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableQuantity").value(5));
    }

    @Test
    void deduplicatesReservationWithSameIdempotencyKeyAndRejectsMismatch() throws Exception {
        String firstBody = mockMvc.perform(post("/api/v1/inventory/SKU-MONITOR/reserve")
                        .header("Idempotency-Key", "inv-idem-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quantity\": 2}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.remainingQuantity").value(6))
                .andReturn().getResponse().getContentAsString();

        String secondBody = mockMvc.perform(post("/api/v1/inventory/SKU-MONITOR/reserve")
                        .header("Idempotency-Key", "inv-idem-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quantity\": 2}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.remainingQuantity").value(6))
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(secondBody).isEqualTo(firstBody);

        mockMvc.perform(post("/api/v1/inventory/SKU-MONITOR/reserve")
                        .header("Idempotency-Key", "inv-idem-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quantity\": 4}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Idempotency Key Conflict"));
    }

    @Test
    void returns409WhenStockIsInsufficient() throws Exception {
        mockMvc.perform(post("/api/v1/inventory/SKU-DOCK/reserve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quantity\": 1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Insufficient Stock"));
    }

    @Test
    void returns400WhenQuantityIsOutOfBounds() throws Exception {
        mockMvc.perform(post("/api/v1/inventory/SKU-KEYBOARD/reserve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quantity\": 0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Validation Failed"));
    }

    @Test
    void protectsChaosEndpointWithAdminKey() throws Exception {
        mockMvc.perform(get("/internal/chaos"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/internal/chaos")
                        .header(AdminKeyGuard.HEADER_NAME, "bad"))
                .andExpect(status().isForbidden());
    }

    @Test
    void injectsFaultAndRecoversAfterReset() throws Exception {
        String payload = """
                {
                  "enabled": true,
                  "latencyMs": 0,
                  "latencyJitterMs": 0,
                  "failureRate": 0.0,
                  "failureStatus": 502,
                  "forceNextFailures": 1
                }
                """;

        mockMvc.perform(put("/internal/chaos")
                        .header(AdminKeyGuard.HEADER_NAME, "inv-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));

        mockMvc.perform(get("/api/v1/inventory/SKU-MOUSE"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.title").value("Downstream Fault Injected"));

        mockMvc.perform(delete("/internal/chaos")
                        .header(AdminKeyGuard.HEADER_NAME, "inv-secret"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/inventory/SKU-MOUSE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableQuantity").value(120));
    }
}
