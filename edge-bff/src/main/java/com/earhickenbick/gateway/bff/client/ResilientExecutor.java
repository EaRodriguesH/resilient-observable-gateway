package com.earhickenbick.gateway.bff.client;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

@Component
public class ResilientExecutor {

    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final RetryRegistry retryRegistry;
    private final BulkheadRegistry bulkheadRegistry;
    private final TimeLimiterRegistry timeLimiterRegistry;
    private final ExecutorService downstreamExecutor;
    private final ScheduledExecutorService timeoutScheduler;

    public ResilientExecutor(
            CircuitBreakerRegistry circuitBreakerRegistry,
            RetryRegistry retryRegistry,
            BulkheadRegistry bulkheadRegistry,
            TimeLimiterRegistry timeLimiterRegistry,
            @Qualifier("downstreamExecutor") ExecutorService downstreamExecutor,
            @Qualifier("timeoutScheduler") ScheduledExecutorService timeoutScheduler
    ) {
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.retryRegistry = retryRegistry;
        this.bulkheadRegistry = bulkheadRegistry;
        this.timeLimiterRegistry = timeLimiterRegistry;
        this.downstreamExecutor = downstreamExecutor;
        this.timeoutScheduler = timeoutScheduler;
    }

    public <T> T executeRead(String name, Supplier<T> action) {
        Retry retry = retryRegistry.retry(name);
        Supplier<T> guardedAttempt = () -> executeSingleAttempt(name, action);
        return Retry.decorateSupplier(retry, guardedAttempt).get();
    }

    public <T> T executeWrite(String name, Supplier<T> action) {
        return executeSingleAttempt(name, action);
    }

    private <T> T executeSingleAttempt(String name, Supplier<T> action) {
        CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker(name);
        Bulkhead bulkhead = bulkheadRegistry.bulkhead(name);
        TimeLimiter timeLimiter = timeLimiterRegistry.timeLimiter(name);
        Map<String, String> mdcSnapshot = MDC.getCopyOfContextMap();

        Supplier<T> timedCall = () -> {
            try {
                return timeLimiter.executeCompletionStage(
                        timeoutScheduler,
                        () -> CompletableFuture.supplyAsync(() -> runWithMdc(mdcSnapshot, action), downstreamExecutor)
                ).toCompletableFuture().join();
            } catch (CompletionException ex) {
                throw mapException(name, ex.getCause());
            } catch (Exception ex) {
                throw mapException(name, ex);
            }
        };

        Supplier<T> decorated = CircuitBreaker.decorateSupplier(
                cb,
                Bulkhead.decorateSupplier(bulkhead, timedCall)
        );

        try {
            return decorated.get();
        } catch (CallNotPermittedException ex) {
            throw new DownstreamUnavailableException(name, "CIRCUIT_OPEN",
                    "Circuit breaker is OPEN for " + name, ex);
        } catch (BulkheadFullException ex) {
            throw new DownstreamUnavailableException(name, "BULKHEAD_FULL",
                    "Bulkhead capacity reached for " + name, ex);
        }
    }

    private <T> T runWithMdc(Map<String, String> snapshot, Supplier<T> action) {
        Map<String, String> previous = MDC.getCopyOfContextMap();
        try {
            if (snapshot != null) {
                MDC.setContextMap(snapshot);
            } else {
                MDC.clear();
            }
            return action.get();
        } finally {
            if (previous != null) {
                MDC.setContextMap(previous);
            } else {
                MDC.clear();
            }
        }
    }

    private RuntimeException mapException(String name, Throwable cause) {
        if (cause instanceof DownstreamNotFoundException ex) {
            return ex;
        }
        if (cause instanceof DownstreamConflictException ex) {
            return ex;
        }
        if (cause instanceof DownstreamUnavailableException ex) {
            return ex;
        }
        if (cause instanceof TimeoutException) {
            return new DownstreamUnavailableException(name, "TIMEOUT",
                    "Downstream call timed out for " + name, cause);
        }
        return new DownstreamUnavailableException(name, "DOWNSTREAM_ERROR",
                "Downstream call failed for " + name + ": " + (cause == null ? "unknown" : cause.getMessage()), cause);
    }
}
