package com.earhickenbick.gateway.inventory.config;

import com.earhickenbick.gateway.common.chaos.AdminKeyGuard;
import com.earhickenbick.gateway.common.chaos.ChaosEngine;
import com.earhickenbick.gateway.common.correlation.CorrelationIdFilter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import java.time.Clock;

@Configuration
public class InventoryConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public ChaosEngine chaosEngine(MeterRegistry meterRegistry) {
        return new ChaosEngine("inventory-service", meterRegistry);
    }

    @Bean
    public AdminKeyGuard adminKeyGuard(@Value("${chaos.admin.api-key:}") String apiKey) {
        return new AdminKeyGuard(apiKey);
    }

    @Bean
    public FilterRegistrationBean<CorrelationIdFilter> correlationIdFilter() {
        FilterRegistrationBean<CorrelationIdFilter> bean = new FilterRegistrationBean<>(new CorrelationIdFilter());
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return bean;
    }
}
