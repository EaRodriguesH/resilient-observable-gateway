package com.earhickenbick.gateway.common.correlation;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

public class CorrelationIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String correlationId = CorrelationHeaders.sanitizeOrGenerate(
                request.getHeader(CorrelationHeaders.HEADER_NAME)
        );
        MDC.put(CorrelationHeaders.MDC_KEY, correlationId);
        response.setHeader(CorrelationHeaders.HEADER_NAME, correlationId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(CorrelationHeaders.MDC_KEY);
        }
    }
}
