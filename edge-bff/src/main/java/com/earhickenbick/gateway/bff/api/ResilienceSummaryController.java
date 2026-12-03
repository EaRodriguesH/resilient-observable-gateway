package com.earhickenbick.gateway.bff.api;

import com.earhickenbick.gateway.bff.api.dto.ResilienceSummaryDto;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/resilience")
public class ResilienceSummaryController {

    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final BulkheadRegistry bulkheadRegistry;

    public ResilienceSummaryController(
            CircuitBreakerRegistry circuitBreakerRegistry,
            BulkheadRegistry bulkheadRegistry
    ) {
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.bulkheadRegistry = bulkheadRegistry;
    }

    @GetMapping("/summary")
    public ResilienceSummaryDto summary() {
        Map<String, ResilienceSummaryDto.CircuitStateView> circuits = new LinkedHashMap<>();
        for (CircuitBreaker cb : circuitBreakerRegistry.getAllCircuitBreakers()) {
            CircuitBreaker.Metrics m = cb.getMetrics();
            circuits.put(cb.getName(), new ResilienceSummaryDto.CircuitStateView(
                    cb.getState().name(),
                    m.getFailureRate(),
                    m.getNumberOfBufferedCalls(),
                    m.getNumberOfFailedCalls(),
                    m.getNumberOfNotPermittedCalls()
            ));
        }

        Map<String, ResilienceSummaryDto.BulkheadStateView> bulkheads = new LinkedHashMap<>();
        for (Bulkhead bh : bulkheadRegistry.getAllBulkheads()) {
            Bulkhead.Metrics m = bh.getMetrics();
            bulkheads.put(bh.getName(), new ResilienceSummaryDto.BulkheadStateView(
                    m.getAvailableConcurrentCalls(),
                    m.getMaxAllowedConcurrentCalls()
            ));
        }

        return new ResilienceSummaryDto(circuits, bulkheads);
    }
}
