package com.gateway.llm_gateway.observability;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Lightweight wrapper over Micrometer Tracing (OpenTelemetry bridge) for creating
 * bounded-tag child spans across auth, rate_limit, cache_lookup, provider_call,
 * and cache_write stages without failing when Tracer is absent in unit tests.
 */
@Component
public class GatewayTracing {

    private final Tracer tracer;

    @Autowired
    public GatewayTracing(ObjectProvider<Tracer> tracerProvider) {
        this(tracerProvider.getIfAvailable());
    }

    public GatewayTracing(Tracer tracer) {
        this.tracer = tracer;
    }

    public static GatewayTracing noop() {
        return new GatewayTracing((Tracer) null);
    }

    public <T> T inSpan(String name, Map<String, String> tags, Supplier<T> work) {
        if (tracer == null) {
            return work.get();
        }
        Span span = tracer.nextSpan().name(name);
        if (tags != null) {
            tags.forEach(span::tag);
        }
        span.start();
        try (Tracer.SpanInScope scope = tracer.withSpan(span)) {
            return work.get();
        } catch (RuntimeException | Error ex) {
            span.error(ex);
            throw ex;
        } finally {
            span.end();
        }
    }

    public void inSpan(String name, Map<String, String> tags, Runnable work) {
        inSpan(name, tags, () -> {
            work.run();
            return null;
        });
    }

    public String currentTraceId() {
        if (tracer == null || tracer.currentSpan() == null) {
            return null;
        }
        return tracer.currentSpan().context().traceId();
    }

    public String currentSpanId() {
        if (tracer == null || tracer.currentSpan() == null) {
            return null;
        }
        return tracer.currentSpan().context().spanId();
    }
}
