package com.gateway.llm_gateway.observability;

import com.gateway.llm_gateway.ratelimit.RateLimitFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Outer observability filter that ensures every request has a correlated
 * requestId, OpenTelemetry traceId/spanId in SLF4J MDC, and X-Request-Id / X-Trace-Id
 * response headers. Runs after Spring Boot's ServerHttpObservationFilter
 * (HIGHEST_PRECEDENCE + 1) so the HTTP observation span is already active.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ObservabilityFilter extends OncePerRequestFilter {

    public static final String HEADER_REQUEST_ID = "X-Request-Id";
    public static final String HEADER_TRACE_ID = "X-Trace-Id";

    private final GatewayTracing gatewayTracing;

    @Autowired
    public ObservabilityFilter(ObjectProvider<GatewayTracing> gatewayTracingProvider) {
        this(gatewayTracingProvider.getIfAvailable(GatewayTracing::noop));
    }

    public ObservabilityFilter(GatewayTracing gatewayTracing) {
        this.gatewayTracing = gatewayTracing != null ? gatewayTracing : GatewayTracing.noop();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String requestId = resolveOrCreateRequestId(request);
        request.setAttribute(RateLimitFilter.REQUEST_ID_ATTR, requestId);
        response.setHeader(HEADER_REQUEST_ID, requestId);

        MDC.put("requestId", requestId);

        String traceId = nonBlankOrNull(gatewayTracing.currentTraceId());
        if (traceId == null) {
            traceId = nonBlankOrNull(MDC.get("traceId"));
        }
        String spanId = nonBlankOrNull(gatewayTracing.currentSpanId());
        if (spanId == null) {
            spanId = nonBlankOrNull(MDC.get("spanId"));
        }

        boolean injectedTraceFallback = false;
        if (traceId == null) {
            traceId = UUID.randomUUID().toString().replace("-", "");
            spanId = traceId.substring(0, 16);
            MDC.put("traceId", traceId);
            MDC.put("spanId", spanId);
            injectedTraceFallback = true;
        }
        response.setHeader(HEADER_TRACE_ID, traceId);

        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove("requestId");
            MDC.remove("tenant");
            if (injectedTraceFallback) {
                MDC.remove("traceId");
                MDC.remove("spanId");
            }
        }
    }

    private String resolveOrCreateRequestId(HttpServletRequest request) {
        Object existing = request.getAttribute(RateLimitFilter.REQUEST_ID_ATTR);
        if (existing instanceof String s && !s.isBlank()) {
            return s;
        }
        String header = request.getHeader(HEADER_REQUEST_ID);
        if (header != null && !header.isBlank() && header.length() <= 64) {
            return header.trim();
        }
        return "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private String nonBlankOrNull(String value) {
        return (value == null || value.isBlank()) ? null : value;
    }
}
