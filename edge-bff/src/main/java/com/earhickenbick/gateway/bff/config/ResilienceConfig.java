package com.earhickenbick.gateway.bff.config;

import com.earhickenbick.gateway.bff.client.DownstreamConflictException;
import com.earhickenbick.gateway.bff.client.DownstreamNotFoundException;
import com.earhickenbick.gateway.bff.client.DownstreamUnavailableException;
import com.earhickenbick.gateway.common.correlation.CorrelationHeaders;
import com.earhickenbick.gateway.common.correlation.CorrelationIdFilter;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedTimeLimiterMetrics;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.MDC;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeoutException;

@Configuration
public class ResilienceConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public FilterRegistrationBean<CorrelationIdFilter> correlationIdFilter() {
        FilterRegistrationBean<CorrelationIdFilter> bean = new FilterRegistrationBean<>(new CorrelationIdFilter());
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return bean;
    }

    @Bean(name = "downstreamExecutor", destroyMethod = "shutdownNow")
    public ExecutorService downstreamExecutor() {
        return Executors.newFixedThreadPool(16);
    }

    @Bean(name = "timeoutScheduler", destroyMethod = "shutdownNow")
    public ScheduledExecutorService timeoutScheduler() {
        return Executors.newScheduledThreadPool(4);
    }

    @Bean(name = "pricingRestClient")
    public RestClient pricingRestClient(RestClient.Builder builder, GatewayProperties props) {
        return buildClient(builder, props.downstreams().pricing());
    }

    @Bean(name = "inventoryRestClient")
    public RestClient inventoryRestClient(RestClient.Builder builder, GatewayProperties props) {
        return buildClient(builder, props.downstreams().inventory());
    }

    private RestClient buildClient(RestClient.Builder builder, GatewayProperties.Endpoint endpoint) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(endpoint.connectTimeoutMs()));
        factory.setReadTimeout(Duration.ofMillis(endpoint.readTimeoutMs()));
        return builder.clone()
                .baseUrl(endpoint.baseUrl())
                .requestFactory(factory)
                .requestInterceptor(correlationPropagationInterceptor())
                .build();
    }

    private ClientHttpRequestInterceptor correlationPropagationInterceptor() {
        return (request, body, execution) -> {
            String correlationId = MDC.get(CorrelationHeaders.MDC_KEY);
            if (correlationId != null && !correlationId.isBlank()) {
                request.getHeaders().set(CorrelationHeaders.HEADER_NAME, correlationId);
            }
            return execution.execute(request, body);
        };
    }

    @Bean
    public CircuitBreakerRegistry circuitBreakerRegistry(GatewayProperties props, MeterRegistry meterRegistry) {
        GatewayProperties.CircuitBreakerProps cb = props.resilience().circuitBreaker();
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowSize(cb.slidingWindowSize())
                .minimumNumberOfCalls(cb.minimumNumberOfCalls())
                .failureRateThreshold(cb.failureRateThreshold())
                .waitDurationInOpenState(Duration.ofMillis(cb.waitDurationOpenMs()))
                .permittedNumberOfCallsInHalfOpenState(cb.permittedHalfOpenCalls())
                .automaticTransitionFromOpenToHalfOpenEnabled(false)
                .ignoreExceptions(DownstreamNotFoundException.class, DownstreamConflictException.class)
                .build();
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(config);
        registry.circuitBreaker("pricing");
        registry.circuitBreaker("inventory");
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry).bindTo(meterRegistry);
        return registry;
    }

    @Bean
    public RetryRegistry retryRegistry(GatewayProperties props, MeterRegistry meterRegistry) {
        GatewayProperties.RetryProps r = props.resilience().retry();
        IntervalFunction interval = IntervalFunction.ofExponentialRandomBackoff(
                Duration.ofMillis(r.initialIntervalMs()),
                r.multiplier(),
                r.randomizationFactor()
        );
        RetryConfig config = RetryConfig.custom()
                .maxAttempts(r.maxAttempts())
                .intervalFunction(interval)
                .retryOnException(ResilienceConfig::isRetryable)
                .ignoreExceptions(DownstreamNotFoundException.class, DownstreamConflictException.class)
                .build();
        RetryRegistry registry = RetryRegistry.of(config);
        registry.retry("pricing");
        registry.retry("inventory");
        TaggedRetryMetrics.ofRetryRegistry(registry).bindTo(meterRegistry);
        return registry;
    }

    static boolean isRetryable(Throwable ex) {
        if (ex instanceof TimeoutException) {
            return true;
        }
        if (ex instanceof DownstreamUnavailableException due) {
            String reason = due.getReason();
            return !"CIRCUIT_OPEN".equals(reason) && !"BULKHEAD_FULL".equals(reason);
        }
        return false;
    }

    @Bean
    public BulkheadRegistry bulkheadRegistry(GatewayProperties props, MeterRegistry meterRegistry) {
        GatewayProperties.BulkheadProps bh = props.resilience().bulkhead();
        BulkheadConfig config = BulkheadConfig.custom()
                .maxConcurrentCalls(bh.maxConcurrentCalls())
                .maxWaitDuration(Duration.ofMillis(bh.maxWaitDurationMs()))
                .build();
        BulkheadRegistry registry = BulkheadRegistry.of(config);
        registry.bulkhead("pricing");
        registry.bulkhead("inventory");
        TaggedBulkheadMetrics.ofBulkheadRegistry(registry).bindTo(meterRegistry);
        return registry;
    }

    @Bean
    public TimeLimiterRegistry timeLimiterRegistry(GatewayProperties props, MeterRegistry meterRegistry) {
        TimeLimiterConfig config = TimeLimiterConfig.custom()
                .timeoutDuration(Duration.ofMillis(props.resilience().timeoutMs()))
                .cancelRunningFuture(true)
                .build();
        TimeLimiterRegistry registry = TimeLimiterRegistry.of(config);
        registry.timeLimiter("pricing");
        registry.timeLimiter("inventory");
        TaggedTimeLimiterMetrics.ofTimeLimiterRegistry(registry).bindTo(meterRegistry);
        return registry;
    }
}
