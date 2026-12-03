package com.earhickenbick.gateway.bff.service;

import com.earhickenbick.gateway.bff.api.dto.CatalogProductViewDto;
import com.earhickenbick.gateway.bff.client.DownstreamNotFoundException;
import com.earhickenbick.gateway.bff.client.DownstreamUnavailableException;
import com.earhickenbick.gateway.bff.client.InventoryClient;
import com.earhickenbick.gateway.bff.client.PricingClient;
import com.earhickenbick.gateway.common.contracts.InventorySnapshotDto;
import com.earhickenbick.gateway.common.contracts.PriceQuoteDto;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.regex.Pattern;

@Service
public class CatalogAggregationService {

    private static final Logger log = LoggerFactory.getLogger(CatalogAggregationService.class);
    private static final Pattern VALID_SKU = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    private final PricingClient pricingClient;
    private final InventoryClient inventoryClient;
    private final StalePriceCache stalePriceCache;
    private final MeterRegistry meterRegistry;
    private final ExecutorService executor;
    private final Clock clock;

    private record Outcome<T>(T value, boolean notFound, DownstreamUnavailableException unavailable) {
        static <T> Outcome<T> ofOk(T value) {
            return new Outcome<>(value, false, null);
        }

        static <T> Outcome<T> ofNotFound() {
            return new Outcome<>(null, true, null);
        }

        static <T> Outcome<T> ofUnavailable(DownstreamUnavailableException ex) {
            return new Outcome<>(null, false, ex);
        }
    }

    public CatalogAggregationService(
            PricingClient pricingClient,
            InventoryClient inventoryClient,
            StalePriceCache stalePriceCache,
            MeterRegistry meterRegistry,
            @Qualifier("downstreamExecutor") ExecutorService executor,
            Clock clock
    ) {
        this.pricingClient = pricingClient;
        this.inventoryClient = inventoryClient;
        this.stalePriceCache = stalePriceCache;
        this.meterRegistry = meterRegistry;
        this.executor = executor;
        this.clock = clock;
    }

    public CatalogProductViewDto getProductView(String rawSku) {
        String sku = validateSku(rawSku);
        Map<String, String> mdcSnapshot = MDC.getCopyOfContextMap();

        CompletableFuture<Outcome<PriceQuoteDto>> priceFuture = CompletableFuture.supplyAsync(
                () -> callWithMdc(mdcSnapshot, () -> fetchPriceSafe(sku)), executor);
        CompletableFuture<Outcome<InventorySnapshotDto>> inventoryFuture = CompletableFuture.supplyAsync(
                () -> callWithMdc(mdcSnapshot, () -> fetchInventorySafe(sku)), executor);

        Outcome<PriceQuoteDto> priceOutcome = priceFuture.join();
        Outcome<InventorySnapshotDto> invOutcome = inventoryFuture.join();

        if (priceOutcome.notFound() && invOutcome.notFound()) {
            meterRegistry.counter("gateway.catalog.requests", "outcome", "not_found").increment();
            throw new DownstreamNotFoundException("catalog", "Product not found for SKU: " + sku);
        }

        List<String> degradedReasons = new ArrayList<>();
        PriceQuoteDto price = priceOutcome.value();
        String priceStatus;

        if (price != null) {
            stalePriceCache.put(price);
            priceStatus = "LIVE";
        } else if (priceOutcome.notFound()) {
            priceStatus = "NOT_FOUND";
            degradedReasons.add("pricing:NOT_FOUND");
        } else {
            String reason = priceOutcome.unavailable().getReason();
            Optional<PriceQuoteDto> cached = stalePriceCache.get(sku);
            if (cached.isPresent()) {
                price = cached.get();
                priceStatus = "STALE_CACHE";
                degradedReasons.add("pricing:" + reason + ":STALE_CACHE");
                recordFallback("pricing", "stale_cache");
            } else {
                priceStatus = "UNAVAILABLE_FALLBACK";
                degradedReasons.add("pricing:" + reason);
                recordFallback("pricing", reason);
            }
        }

        InventorySnapshotDto inv = invOutcome.value();
        String inventoryStatus;
        if (inv != null) {
            inventoryStatus = "LIVE";
        } else if (invOutcome.notFound()) {
            inventoryStatus = "NOT_FOUND";
            degradedReasons.add("inventory:NOT_FOUND");
        } else {
            String reason = invOutcome.unavailable().getReason();
            inventoryStatus = "UNAVAILABLE_FALLBACK";
            degradedReasons.add("inventory:" + reason);
            recordFallback("inventory", reason);
        }

        if ("UNAVAILABLE_FALLBACK".equals(priceStatus) && "UNAVAILABLE_FALLBACK".equals(inventoryStatus)) {
            meterRegistry.counter("gateway.catalog.requests", "outcome", "unavailable").increment();
            throw new DownstreamUnavailableException(
                    "catalog",
                    "ALL_DOWNSTREAMS_UNAVAILABLE",
                    "Both pricing-service and inventory-service are currently unavailable"
            );
        }

        boolean degraded = !degradedReasons.isEmpty();
        meterRegistry.counter("gateway.catalog.requests", "outcome", degraded ? "degraded" : "ok").increment();
        if (degraded) {
            log.warn("Serving degraded catalog response for sku={} reasons={}", sku, degradedReasons);
        }

        return new CatalogProductViewDto(
                sku,
                price != null ? price.unitPriceCents() : null,
                price != null ? price.currency() : null,
                priceStatus,
                inv != null ? inv.availableQuantity() : null,
                inv != null ? inv.inStock() : null,
                inv != null ? inv.warehouse() : null,
                inventoryStatus,
                degraded,
                List.copyOf(degradedReasons),
                clock.instant()
        );
    }

    private Outcome<PriceQuoteDto> fetchPriceSafe(String sku) {
        try {
            return Outcome.ofOk(pricingClient.fetchPrice(sku));
        } catch (DownstreamNotFoundException ex) {
            return Outcome.ofNotFound();
        } catch (DownstreamUnavailableException ex) {
            return Outcome.ofUnavailable(ex);
        }
    }

    private Outcome<InventorySnapshotDto> fetchInventorySafe(String sku) {
        try {
            return Outcome.ofOk(inventoryClient.fetchInventory(sku));
        } catch (DownstreamNotFoundException ex) {
            return Outcome.ofNotFound();
        } catch (DownstreamUnavailableException ex) {
            return Outcome.ofUnavailable(ex);
        }
    }

    private void recordFallback(String downstream, String reason) {
        meterRegistry.counter("gateway.fallback.activations",
                "downstream", downstream,
                "reason", reason).increment();
    }

    private <T> T callWithMdc(Map<String, String> snapshot, java.util.function.Supplier<T> supplier) {
        Map<String, String> previous = MDC.getCopyOfContextMap();
        try {
            if (snapshot != null) {
                MDC.setContextMap(snapshot);
            } else {
                MDC.clear();
            }
            return supplier.get();
        } finally {
            if (previous != null) {
                MDC.setContextMap(previous);
            } else {
                MDC.clear();
            }
        }
    }

    public static String validateSku(String rawSku) {
        if (rawSku == null || rawSku.isBlank() || rawSku.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Invalid SKU format");
        }
        String trimmed = rawSku.trim();
        if (!VALID_SKU.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("SKU must match [A-Za-z0-9._-] and length 1..64");
        }
        return trimmed;
    }
}
