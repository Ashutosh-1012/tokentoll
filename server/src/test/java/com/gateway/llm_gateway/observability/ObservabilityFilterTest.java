package com.gateway.llm_gateway.observability;

import com.gateway.llm_gateway.ratelimit.RateLimitFilter;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ObservabilityFilterTest {

    @Test
    void populatesAndCleansUpMdcAndResponseHeadersWithFallbackTrace() throws Exception {
        ObservabilityFilter filter = new ObservabilityFilter(GatewayTracing.noop());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/chat/completions");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> mdcReqId = new AtomicReference<>();
        AtomicReference<String> mdcTraceId = new AtomicReference<>();
        AtomicReference<String> mdcSpanId = new AtomicReference<>();

        FilterChain chain = (req, res) -> {
            mdcReqId.set(MDC.get("requestId"));
            mdcTraceId.set(MDC.get("traceId"));
            mdcSpanId.set(MDC.get("spanId"));
            MDC.put("tenant", "demo-tenant");
        };

        filter.doFilter(request, response, chain);

        assertThat(mdcReqId.get()).startsWith("req_");
        assertThat(mdcTraceId.get()).hasSize(32);
        assertThat(mdcSpanId.get()).hasSize(16);
        assertThat(response.getHeader(ObservabilityFilter.HEADER_REQUEST_ID)).isEqualTo(mdcReqId.get());
        assertThat(response.getHeader(ObservabilityFilter.HEADER_TRACE_ID)).isEqualTo(mdcTraceId.get());
        assertThat(request.getAttribute(RateLimitFilter.REQUEST_ID_ATTR)).isEqualTo(mdcReqId.get());

        // MDC must be cleaned after request finishes
        assertThat(MDC.get("requestId")).isNull();
        assertThat(MDC.get("traceId")).isNull();
        assertThat(MDC.get("spanId")).isNull();
        assertThat(MDC.get("tenant")).isNull();
    }

    @Test
    void preservesActiveOtelTraceIdAndIncomingRequestId() throws Exception {
        Tracer tracer = mock(Tracer.class);
        Span span = mock(Span.class);
        TraceContext ctx = mock(TraceContext.class);
        when(tracer.currentSpan()).thenReturn(span);
        when(span.context()).thenReturn(ctx);
        when(ctx.traceId()).thenReturn("4bf92f3577b34da6a3ce929d0e0e4736");
        when(ctx.spanId()).thenReturn("00f067aa0ba902b7");

        ObservabilityFilter filter = new ObservabilityFilter(new GatewayTracing(tracer));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/chat/completions");
        request.addHeader(ObservabilityFilter.HEADER_REQUEST_ID, "client-req-42");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {});

        assertThat(response.getHeader(ObservabilityFilter.HEADER_REQUEST_ID)).isEqualTo("client-req-42");
        assertThat(response.getHeader(ObservabilityFilter.HEADER_TRACE_ID))
                .isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    }
}
