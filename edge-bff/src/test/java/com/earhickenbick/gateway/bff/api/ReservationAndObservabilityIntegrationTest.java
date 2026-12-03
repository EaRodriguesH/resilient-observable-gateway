package com.earhickenbick.gateway.bff.api;

import com.earhickenbick.gateway.bff.service.IdempotencyStore;
import com.earhickenbick.gateway.bff.service.StalePriceCache;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.QueueDispatcher;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
class ReservationAndObservabilityIntegrationTest {

    private static MockWebServer pricingServer;
    private static MockWebServer inventoryServer;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @Autowired
    private IdempotencyStore idempotencyStore;

    @Autowired
    private StalePriceCache stalePriceCache;

    @BeforeAll
    static void startServers() throws IOException {
        pricingServer = new MockWebServer();
        inventoryServer = new MockWebServer();
        pricingServer.start();
        inventoryServer.start();
    }

    @AfterAll
    static void stopServers() throws IOException {
        pricingServer.shutdown();
        inventoryServer.shutdown();
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("gateway.downstreams.pricing.base-url", () -> pricingServer.url("/").toString());
        registry.add("gateway.downstreams.inventory.base-url", () -> inventoryServer.url("/").toString());
        registry.add("gateway.downstreams.inventory.read-timeout-ms", () -> "900");
        registry.add("gateway.resilience.timeout-ms", () -> "500");
        registry.add("gateway.resilience.retry.max-attempts", () -> "2");
        registry.add("gateway.resilience.retry.initial-interval-ms", () -> "20");
        registry.add("gateway.resilience.bulkhead.max-concurrent-calls", () -> "1");
        registry.add("gateway.resilience.bulkhead.max-wait-duration-ms", () -> "15");
    }

    @BeforeEach
    void resetState() throws InterruptedException {
        pricingServer.setDispatcher(new QueueDispatcher());
        inventoryServer.setDispatcher(new QueueDispatcher());
        while (pricingServer.takeRequest(10, TimeUnit.MILLISECONDS) != null) {
            // drain
        }
        while (inventoryServer.takeRequest(10, TimeUnit.MILLISECONDS) != null) {
            // drain
        }
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        idempotencyStore.clear();
        stalePriceCache.clear();
    }

    private static MockResponse json(int code, String body) {
        return new MockResponse()
                .setResponseCode(code)
                .addHeader("Content-Type", "application/json")
                .setBody(body);
    }

    private static String priceJson(String sku, long cents) {
        return """
                {"sku":"%s","unitPriceCents":%d,"currency":"USD","updatedAt":"2026-12-03T12:00:00Z"}
                """.formatted(sku, cents);
    }

    private static String reservationJson(String resId, String sku, int qty, int remaining) {
        return """
                {"reservationId":"%s","sku":"%s","reservedQuantity":%d,"remainingQuantity":%d,"warehouse":"US-EAST-1","reservedAt":"2026-12-03T12:00:00Z"}
                """.formatted(resId, sku, qty, remaining);
    }

    @Test
    void createsReservationAndCalculatesTotalPriceCents() throws Exception {
        pricingServer.enqueue(json(200, priceJson("SKU-KEYBOARD", 14990)));
        inventoryServer.enqueue(json(201, reservationJson("res-abc-1", "SKU-KEYBOARD", 2, 40)));

        mockMvc.perform(post("/api/v1/reservations")
                        .header(ReservationController.IDEMPOTENCY_HEADER, "req-001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-KEYBOARD\",\"quantity\":2}"))
                .andExpect(status().isCreated())
                .andExpect(header().string(ReservationController.REPLAYED_HEADER, "false"))
                .andExpect(jsonPath("$.reservationId").value("res-abc-1"))
                .andExpect(jsonPath("$.totalPriceCents").value(29980))
                .andExpect(jsonPath("$.remainingQuantity").value(40));
    }

    @Test
    void replaysIdempotentReservationWithoutCallingDownstreamsAgain() throws Exception {
        pricingServer.enqueue(json(200, priceJson("SKU-MOUSE", 5990)));
        inventoryServer.enqueue(json(201, reservationJson("res-abc-2", "SKU-MOUSE", 3, 117)));

        mockMvc.perform(post("/api/v1/reservations")
                        .header(ReservationController.IDEMPOTENCY_HEADER, "req-replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-MOUSE\",\"quantity\":3}"))
                .andExpect(status().isCreated())
                .andExpect(header().string(ReservationController.REPLAYED_HEADER, "false"));

        int pricingBefore = pricingServer.getRequestCount();
        int inventoryBefore = inventoryServer.getRequestCount();

        mockMvc.perform(post("/api/v1/reservations")
                        .header(ReservationController.IDEMPOTENCY_HEADER, "req-replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-MOUSE\",\"quantity\":3}"))
                .andExpect(status().isOk())
                .andExpect(header().string(ReservationController.REPLAYED_HEADER, "true"))
                .andExpect(jsonPath("$.reservationId").value("res-abc-2"))
                .andExpect(jsonPath("$.totalPriceCents").value(17970));

        assertThat(pricingServer.getRequestCount()).isEqualTo(pricingBefore);
        assertThat(inventoryServer.getRequestCount()).isEqualTo(inventoryBefore);
    }

    @Test
    void rejectsIdempotencyKeyReusedWithDifferentPayload() throws Exception {
        pricingServer.enqueue(json(200, priceJson("SKU-MOUSE", 5990)));
        inventoryServer.enqueue(json(201, reservationJson("res-abc-3", "SKU-MOUSE", 1, 119)));

        mockMvc.perform(post("/api/v1/reservations")
                        .header(ReservationController.IDEMPOTENCY_HEADER, "req-conflict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-MOUSE\",\"quantity\":1}"))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/reservations")
                        .header(ReservationController.IDEMPOTENCY_HEADER, "req-conflict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-MOUSE\",\"quantity\":5}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Idempotency Key Conflict"));
    }

    @Test
    void rejectsReservationWithoutIdempotencyKey() throws Exception {
        mockMvc.perform(post("/api/v1/reservations")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-MOUSE\",\"quantity\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Invalid Request"));
    }

    @Test
    void propagates409InsufficientStockWithoutRetryingWrite() throws Exception {
        pricingServer.enqueue(json(200, priceJson("SKU-DOCK", 32900)));
        inventoryServer.enqueue(json(409, "{\"title\":\"Insufficient Stock\",\"status\":409}"));
        int inventoryBefore = inventoryServer.getRequestCount();

        mockMvc.perform(post("/api/v1/reservations")
                        .header(ReservationController.IDEMPOTENCY_HEADER, "req-nostock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-DOCK\",\"quantity\":1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Downstream Conflict"));

        assertThat(inventoryServer.getRequestCount() - inventoryBefore).isEqualTo(1);
    }

    @Test
    void rejectsOverflowCallWhenBulkheadIsSaturated() throws Exception {
        pricingServer.enqueue(json(200, priceJson("SKU-HEADSET", 24900))
                .setBodyDelay(400, TimeUnit.MILLISECONDS));
        inventoryServer.enqueue(json(201, reservationJson("res-bh-1", "SKU-HEADSET", 1, 24)));
        pricingServer.enqueue(json(200, priceJson("SKU-HEADSET", 24900)));
        inventoryServer.enqueue(json(201, reservationJson("res-bh-2", "SKU-HEADSET", 1, 23)));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> first = pool.submit(() -> mockMvc.perform(post("/api/v1/reservations")
                            .header(ReservationController.IDEMPOTENCY_HEADER, "bh-1")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"sku\":\"SKU-HEADSET\",\"quantity\":1}"))
                    .andReturn());

            Thread.sleep(80);

            MvcResult second = mockMvc.perform(post("/api/v1/reservations")
                            .header(ReservationController.IDEMPOTENCY_HEADER, "bh-2")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"sku\":\"SKU-HEADSET\",\"quantity\":1}"))
                    .andReturn();

            MvcResult firstResult = first.get(5, TimeUnit.SECONDS);
            assertThat(firstResult.getResponse().getStatus()).isEqualTo(201);
            assertThat(second.getResponse().getStatus()).isEqualTo(503);
            assertThat(second.getResponse().getContentAsString()).contains("BULKHEAD_FULL");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void exposesProbesPrometheusMetricsAndResilienceSummary() throws Exception {
        pricingServer.enqueue(json(200, priceJson("SKU-KEYBOARD", 14990)));
        inventoryServer.enqueue(json(200,
                "{\"sku\":\"SKU-KEYBOARD\",\"availableQuantity\":42,\"inStock\":true,\"warehouse\":\"US-EAST-1\",\"updatedAt\":\"2026-12-03T12:00:00Z\"}"));

        mockMvc.perform(get("/api/v1/catalog/SKU-KEYBOARD"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("resilience4j_circuitbreaker_state")))
                .andExpect(content().string(containsString("gateway_catalog_requests_total")));

        mockMvc.perform(get("/api/v1/resilience/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.circuitBreakers.pricing.state").value("CLOSED"))
                .andExpect(jsonPath("$.bulkheads.inventory.maxAllowedConcurrentCalls").value(1));
    }

    @Test
    void propagatesIdempotencyKeyAcrossWriteTimeoutAndSafeRetry() throws Exception {
        pricingServer.enqueue(json(200, priceJson("SKU-KEYBOARD", 14990)));
        inventoryServer.enqueue(json(201, reservationJson("res-timeout-1", "SKU-KEYBOARD", 1, 41))
                .setBodyDelay(700, TimeUnit.MILLISECONDS));

        mockMvc.perform(post("/api/v1/reservations")
                        .header(ReservationController.IDEMPOTENCY_HEADER, "req-timeout-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-KEYBOARD\",\"quantity\":1}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.reason").value("TIMEOUT"));

        pricingServer.enqueue(json(200, priceJson("SKU-KEYBOARD", 14990)));
        inventoryServer.enqueue(json(201, reservationJson("res-timeout-1", "SKU-KEYBOARD", 1, 41)));

        mockMvc.perform(post("/api/v1/reservations")
                        .header(ReservationController.IDEMPOTENCY_HEADER, "req-timeout-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sku\":\"SKU-KEYBOARD\",\"quantity\":1}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reservationId").value("res-timeout-1"));

        RecordedRequest firstInv = inventoryServer.takeRequest(1, TimeUnit.SECONDS);
        RecordedRequest secondInv = inventoryServer.takeRequest(1, TimeUnit.SECONDS);
        assertThat(firstInv).isNotNull();
        assertThat(secondInv).isNotNull();
        assertThat(firstInv.getHeader("Idempotency-Key")).isEqualTo("req-timeout-01");
        assertThat(secondInv.getHeader("Idempotency-Key")).isEqualTo("req-timeout-01");
    }
}
