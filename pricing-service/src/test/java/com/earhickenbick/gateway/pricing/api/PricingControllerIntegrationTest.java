package com.earhickenbick.gateway.pricing.api;

import com.earhickenbick.gateway.common.chaos.AdminKeyGuard;
import com.earhickenbick.gateway.common.chaos.ChaosEngine;
import com.earhickenbick.gateway.common.correlation.CorrelationHeaders;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "chaos.admin.api-key=test-admin-key")
class PricingControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ChaosEngine chaosEngine;

    @BeforeEach
    void resetChaos() {
        chaosEngine.reset();
    }

    @Test
    void returnsPriceForKnownSkuAndPropagatesCorrelationId() throws Exception {
        mockMvc.perform(get("/api/v1/prices/SKU-KEYBOARD")
                        .header(CorrelationHeaders.HEADER_NAME, "corr-price-01"))
                .andExpect(status().isOk())
                .andExpect(header().string(CorrelationHeaders.HEADER_NAME, "corr-price-01"))
                .andExpect(jsonPath("$.sku").value("SKU-KEYBOARD"))
                .andExpect(jsonPath("$.unitPriceCents").value(14990))
                .andExpect(jsonPath("$.currency").value("USD"));
    }

    @Test
    void returns404ProblemDetailForUnknownSku() throws Exception {
        mockMvc.perform(get("/api/v1/prices/SKU-UNKNOWN"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Price Not Found"))
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void rejectsChaosEndpointWithoutAdminKey() throws Exception {
        mockMvc.perform(get("/internal/chaos"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.title").value("Admin Access Denied"));
    }

    @Test
    void rejectsChaosEndpointWithWrongAdminKey() throws Exception {
        mockMvc.perform(get("/internal/chaos")
                        .header(AdminKeyGuard.HEADER_NAME, "wrong-key"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.title").value("Admin Access Denied"));
    }

    @Test
    void injectsFaultWhenChaosEnabledAndRecoversAfterReset() throws Exception {
        String body = """
                {
                  "enabled": true,
                  "latencyMs": 0,
                  "latencyJitterMs": 0,
                  "failureRate": 0.0,
                  "failureStatus": 503,
                  "forceNextFailures": 1
                }
                """;

        mockMvc.perform(put("/internal/chaos")
                        .header(AdminKeyGuard.HEADER_NAME, "test-admin-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.remainingForcedFailures").value(1));

        mockMvc.perform(get("/api/v1/prices/SKU-KEYBOARD"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.title").value("Downstream Fault Injected"));

        mockMvc.perform(delete("/internal/chaos")
                        .header(AdminKeyGuard.HEADER_NAME, "test-admin-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        mockMvc.perform(get("/api/v1/prices/SKU-KEYBOARD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unitPriceCents").value(14990));
    }

    @Test
    void rejectsUnknownFieldInChaosPayload() throws Exception {
        String body = """
                {
                  "enabled": true,
                  "latencyMs": 0,
                  "latencyJitterMs": 0,
                  "failureRate": 0.0,
                  "failureStatus": 503,
                  "forceNextFailures": 0,
                  "unexpected": true
                }
                """;

        mockMvc.perform(put("/internal/chaos")
                        .header(AdminKeyGuard.HEADER_NAME, "test-admin-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Malformed Payload"));
    }
}
