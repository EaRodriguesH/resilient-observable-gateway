package com.earhickenbick.gateway.bff.api;

import com.earhickenbick.gateway.bff.service.StalePriceCache;
import com.earhickenbick.gateway.common.correlation.CorrelationHeaders;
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
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class CatalogResilienceIntegrationTest {

    private static MockWebServer pricingServer;
    private static MockWebServer inventoryServer;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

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
        shutdownQuietly(pricingServer);
        shutdownQuietly(inventoryServer);
    }

    private static void shutdownQuietly(MockWebServer server) {
        try {
            server.shutdown();
        } catch (IOException ignored) {
            // slow CI runners may keep delayed responses in flight; the JVM exits right after
        }
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("gateway.downstreams.pricing.base-url", () -> pricingServer.url("/").toString());
        registry.add("gateway.downstreams.inventory.base-url", () -> inventoryServer.url("/").toString());
        registry.add("gateway.downstreams.pricing.read-timeout-ms", () -> "3000");
        registry.add("gateway.downstreams.inventory.read-timeout-ms", () -> "3000");
        registry.add("gateway.resilience.timeout-ms", () -> "1000");
        registry.add("gateway.resilience.retry.max-attempts", () -> "3");
        registry.add("gateway.resilience.retry.initial-interval-ms", () -> "20");
        registry.add("gateway.resilience.circuit-breaker.sliding-window-size", () -> "4");
        registry.add("gateway.resilience.circuit-breaker.minimum-number-of-calls", () -> "4");
        registry.add("gateway.resilience.circuit-breaker.failure-rate-threshold", () -> "50.0");
        registry.add("gateway.resilience.circuit-breaker.wait-duration-open-ms", () -> "15000");
    }

    @BeforeEach
    void resetState() throws InterruptedException {
        pricingServer.setDispatcher(new QueueDispatcher());
        inventoryServer.setDispatcher(new QueueDispatcher());
        while (pricingServer.takeRequest(10, TimeUnit.MILLISECONDS) != null) {
            // drain prior recorded requests
        }
        while (inventoryServer.takeRequest(10, TimeUnit.MILLISECONDS) != null) {
            // drain prior recorded requests
        }
        circuitBreakerRegistry.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        stalePriceCache.clear();
    }

    private static MockResponse jsonOk(String body) {
        return new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(body);
    }

    private static String priceJson(String sku, long cents) {
        return """
                {"sku":"%s","unitPriceCents":%d,"currency":"USD","updatedAt":"2026-12-03T12:00:00Z"}
                """.formatted(sku, cents);
    }

    private static String inventoryJson(String sku, int qty) {
        return """
                {"sku":"%s","availableQuantity":%d,"inStock":%s,"warehouse":"US-EAST-1","updatedAt":"2026-12-03T12:00:00Z"}
                """.formatted(sku, qty, qty > 0);
    }

    @Test
    void aggregatesLivePriceAndInventoryAndPropagatesCorrelationId() throws Exception {
        pricingServer.enqueue(jsonOk(priceJson("SKU-KEYBOARD", 14990)));
        inventoryServer.enqueue(jsonOk(inventoryJson("SKU-KEYBOARD", 42)));

        mockMvc.perform(get("/api/v1/catalog/SKU-KEYBOARD")
                        .header(CorrelationHeaders.HEADER_NAME, "corr-edge-01"))
                .andExpect(status().isOk())
                .andExpect(header().string(CorrelationHeaders.HEADER_NAME, "corr-edge-01"))
                .andExpect(header().doesNotExist("X-Gateway-Degraded"))
                .andExpect(jsonPath("$.sku").value("SKU-KEYBOARD"))
                .andExpect(jsonPath("$.unitPriceCents").value(14990))
                .andExpect(jsonPath("$.priceStatus").value("LIVE"))
                .andExpect(jsonPath("$.availableQuantity").value(42))
                .andExpect(jsonPath("$.inventoryStatus").value("LIVE"))
                .andExpect(jsonPath("$.degraded").value(false));

        RecordedRequest priceReq = pricingServer.takeRequest(1, TimeUnit.SECONDS);
        RecordedRequest invReq = inventoryServer.takeRequest(1, TimeUnit.SECONDS);
        assertThat(priceReq).isNotNull();
        assertThat(invReq).isNotNull();
        assertThat(priceReq.getHeader(CorrelationHeaders.HEADER_NAME)).isEqualTo("corr-edge-01");
        assertThat(invReq.getHeader(CorrelationHeaders.HEADER_NAME)).isEqualTo("corr-edge-01");
    }

    @Test
    void retriesTransient503AndSucceedsOnThirdAttempt() throws Exception {
        pricingServer.enqueue(new MockResponse().setResponseCode(503));
        pricingServer.enqueue(new MockResponse().setResponseCode(503));
        pricingServer.enqueue(jsonOk(priceJson("SKU-MOUSE", 5990)));
        inventoryServer.enqueue(jsonOk(inventoryJson("SKU-MOUSE", 120)));

        mockMvc.perform(get("/api/v1/catalog/SKU-MOUSE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unitPriceCents").value(5990))
                .andExpect(jsonPath("$.priceStatus").value("LIVE"))
                .andExpect(jsonPath("$.degraded").value(false));
    }

    @Test
    void doesNotRetry404AndReturnsNotFoundProblemDetail() throws Exception {
        int beforePricing = pricingServer.getRequestCount();
        int beforeInventory = inventoryServer.getRequestCount();

        pricingServer.enqueue(new MockResponse().setResponseCode(404));
        inventoryServer.enqueue(new MockResponse().setResponseCode(404));

        mockMvc.perform(get("/api/v1/catalog/SKU-NOPE"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.title").value("Resource Not Found"));

        assertThat(pricingServer.getRequestCount() - beforePricing).isEqualTo(1);
        assertThat(inventoryServer.getRequestCount() - beforeInventory).isEqualTo(1);
    }

    @Test
    void returnsExplicitDegradedFallbackWhenInventoryFails() throws Exception {
        pricingServer.enqueue(jsonOk(priceJson("SKU-HEADSET", 24900)));
        inventoryServer.enqueue(new MockResponse().setResponseCode(503));
        inventoryServer.enqueue(new MockResponse().setResponseCode(503));
        inventoryServer.enqueue(new MockResponse().setResponseCode(503));

        mockMvc.perform(get("/api/v1/catalog/SKU-HEADSET"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Gateway-Degraded", "true"))
                .andExpect(jsonPath("$.degraded").value(true))
                .andExpect(jsonPath("$.priceStatus").value("LIVE"))
                .andExpect(jsonPath("$.inventoryStatus").value("UNAVAILABLE_FALLBACK"))
                .andExpect(jsonPath("$.availableQuantity").doesNotExist())
                .andExpect(jsonPath("$.degradedReasons", hasItem(containsString("inventory:"))));
    }

    @Test
    void servesStalePriceCacheWhenPricingLaterFails() throws Exception {
        pricingServer.enqueue(jsonOk(priceJson("SKU-WEBCAM", 19950)));
        inventoryServer.enqueue(jsonOk(inventoryJson("SKU-WEBCAM", 15)));

        mockMvc.perform(get("/api/v1/catalog/SKU-WEBCAM"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceStatus").value("LIVE"));

        pricingServer.enqueue(new MockResponse().setResponseCode(502));
        pricingServer.enqueue(new MockResponse().setResponseCode(502));
        pricingServer.enqueue(new MockResponse().setResponseCode(502));
        inventoryServer.enqueue(jsonOk(inventoryJson("SKU-WEBCAM", 15)));

        mockMvc.perform(get("/api/v1/catalog/SKU-WEBCAM"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Gateway-Degraded", "true"))
                .andExpect(jsonPath("$.degraded").value(true))
                .andExpect(jsonPath("$.unitPriceCents").value(19950))
                .andExpect(jsonPath("$.priceStatus").value("STALE_CACHE"));
    }

    @Test
    void triggersTimeoutFallbackWhenInventoryExceedsTimeLimiter() throws Exception {
        pricingServer.enqueue(jsonOk(priceJson("SKU-MONITOR", 89900)));
        for (int i = 0; i < 3; i++) {
            inventoryServer.enqueue(jsonOk(inventoryJson("SKU-MONITOR", 8))
                    .setBodyDelay(1500, TimeUnit.MILLISECONDS));
        }

        mockMvc.perform(get("/api/v1/catalog/SKU-MONITOR"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Gateway-Degraded", "true"))
                .andExpect(jsonPath("$.inventoryStatus").value("UNAVAILABLE_FALLBACK"))
                .andExpect(jsonPath("$.degradedReasons", hasItem("inventory:TIMEOUT")));
    }

    @Test
    void opensCircuitBreakerAfterConsecutiveFailuresAndShortCircuitsNextCall() throws Exception {
        // Two requests * 3 retries = 6 failures (>= minimumNumberOfCalls=4), opening pricing CB
        for (int i = 0; i < 6; i++) {
            pricingServer.enqueue(new MockResponse().setResponseCode(503));
        }
        inventoryServer.enqueue(jsonOk(inventoryJson("SKU-DOCK", 5)));
        inventoryServer.enqueue(jsonOk(inventoryJson("SKU-DOCK", 5)));

        mockMvc.perform(get("/api/v1/catalog/SKU-DOCK")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/catalog/SKU-DOCK")).andExpect(status().isOk());

        assertThat(circuitBreakerRegistry.circuitBreaker("pricing").getState())
                .isEqualTo(CircuitBreaker.State.OPEN);

        int pricingCallsBeforeShortCircuit = pricingServer.getRequestCount();
        long notPermittedBefore = circuitBreakerRegistry.circuitBreaker("pricing")
                .getMetrics().getNumberOfNotPermittedCalls();
        inventoryServer.enqueue(jsonOk(inventoryJson("SKU-DOCK", 5)));

        long startNanos = System.nanoTime();
        mockMvc.perform(get("/api/v1/catalog/SKU-DOCK"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceStatus").value("UNAVAILABLE_FALLBACK"))
                .andExpect(jsonPath("$.degradedReasons", hasItem("pricing:CIRCUIT_OPEN")));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        assertThat(pricingServer.getRequestCount()).isEqualTo(pricingCallsBeforeShortCircuit);
        assertThat(circuitBreakerRegistry.circuitBreaker("pricing")
                .getMetrics().getNumberOfNotPermittedCalls() - notPermittedBefore).isEqualTo(1L);
        assertThat(elapsedMs).isLessThan(150L);
    }

    @Test
    void returns503ProblemDetailWhenBothDownstreamsFailWithoutCache() throws Exception {
        for (int i = 0; i < 3; i++) {
            pricingServer.enqueue(new MockResponse().setResponseCode(503));
            inventoryServer.enqueue(new MockResponse().setResponseCode(503));
        }

        mockMvc.perform(get("/api/v1/catalog/SKU-KEYBOARD")
                        .header(CorrelationHeaders.HEADER_NAME, "corr-503-test"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.title").value("Gateway Dependency Unavailable"))
                .andExpect(jsonPath("$.reason").value("ALL_DOWNSTREAMS_UNAVAILABLE"))
                .andExpect(jsonPath("$.correlationId").value("corr-503-test"));
    }
}
