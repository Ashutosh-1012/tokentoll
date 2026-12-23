package com.gateway.llm_gateway.observability;

import com.gateway.llm_gateway.config.GatewayProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Centralized Micrometer instrumentation with strict tag-cardinality bounds.
 *
 * Metrics exposed for Prometheus (/actuator/prometheus):
 * - llm_gateway_requests_total          (Counter: provider, model, status, cache)
 * - llm_gateway_latency_seconds         (Timer histogram: provider, model, cache)
 * - llm_gateway_token_usage_total       (Counter: provider, model, direction)
 * - llm_gateway_circuit_breaker_state   (Gauge: provider -> 0 CLOSED, 1 HALF_OPEN, 2 OPEN)
 * - gateway_failovers_total             (Counter: from_provider, to_provider)
 * - gateway_cost_usd_total              (Counter: provider, model)
 */
@Service
public class GatewayMetricsService {

    private static final Set<String> ALLOWED_PROVIDERS = Set.of(
            "openai", "ollama", "mock", "cache", "all", "none", "unknown"
    );

    private static final Set<String> BASE_ALLOWED_MODELS = Set.of(
            "default-small", "default-large", "mock-only",
            "gpt-4o-mini", "gpt-4o", "llama3.2", "llama3.3",
            "mock-small", "mock-large", "unknown"
    );

    private static final Set<String> ALLOWED_CACHE_STATUSES = Set.of("HIT", "MISS", "BYPASS");

    private static final Map<String, double[]> MODEL_USD_PER_1M_TOKENS = Map.of(
            "gpt-4o-mini", new double[]{0.15, 0.60},
            "default-small", new double[]{0.15, 0.60},
            "gpt-4o", new double[]{2.50, 10.00},
            "default-large", new double[]{2.50, 10.00}
    );

    private final MeterRegistry meterRegistry;
    private final Set<String> allowedModels;
    private final Set<String> registeredBreakerGauges = ConcurrentHashMap.newKeySet();

    @Autowired
    public GatewayMetricsService(ObjectProvider<MeterRegistry> meterRegistryProvider,
                                 GatewayProperties gatewayProperties,
                                 ObjectProvider<CircuitBreakerRegistry> cbRegistryProvider) {
        this(meterRegistryProvider.getIfAvailable(SimpleMeterRegistry::new),
                gatewayProperties,
                cbRegistryProvider.getIfAvailable());
    }

    public GatewayMetricsService(MeterRegistry meterRegistry,
                                 GatewayProperties gatewayProperties,
                                 CircuitBreakerRegistry circuitBreakerRegistry) {
        this.meterRegistry = meterRegistry != null ? meterRegistry : new SimpleMeterRegistry();
        this.allowedModels = buildAllowedModels(gatewayProperties);

        if (circuitBreakerRegistry != null) {
            for (String provider : ListOfCoreProviders()) {
                ensureCircuitBreakerGauge(provider, circuitBreakerRegistry);
            }
            circuitBreakerRegistry.getAllCircuitBreakers()
                    .forEach(cb -> ensureCircuitBreakerGauge(cb.getName(), circuitBreakerRegistry));
            circuitBreakerRegistry.getEventPublisher()
                    .onEntryAdded(event -> ensureCircuitBreakerGauge(
                            event.getAddedEntry().getName(), circuitBreakerRegistry));
        }
    }

    /**
     * Lightweight no-op instance for unit tests that do not test metrics.
     */
    public static GatewayMetricsService noop() {
        return new GatewayMetricsService(new SimpleMeterRegistry(), new GatewayProperties(), null);
    }

    private static Set<String> ListOfCoreProviders() {
        return Set.of("openai", "ollama", "mock");
    }

    public void recordRequest(String provider, String model, int httpStatus, String cacheStatus, long latencyMs) {
        String p = boundProvider(provider);
        String m = boundModel(model);
        String s = boundStatus(httpStatus);
        String c = boundCacheStatus(cacheStatus);

        Counter.builder("llm.gateway.requests")
                .description("Total requests handled by LLM Gateway")
                .tag("provider", p)
                .tag("model", m)
                .tag("status", s)
                .tag("cache", c)
                .register(meterRegistry)
                .increment();

        Timer.builder("llm.gateway.latency")
                .description("End-to-end request latency in seconds")
                .publishPercentileHistogram()
                .tag("provider", p)
                .tag("model", m)
                .tag("cache", c)
                .register(meterRegistry)
                .record(Duration.ofMillis(Math.max(0L, latencyMs)));
    }

    public void recordTokenUsage(String provider, String model, int promptTokens, int completionTokens) {
        String p = boundProvider(provider);
        String m = boundModel(model);

        if (promptTokens > 0) {
            Counter.builder("llm.gateway.token.usage")
                    .description("Total LLM tokens processed")
                    .tag("provider", p)
                    .tag("model", m)
                    .tag("direction", "prompt")
                    .register(meterRegistry)
                    .increment(promptTokens);
        }
        if (completionTokens > 0) {
            Counter.builder("llm.gateway.token.usage")
                    .description("Total LLM tokens processed")
                    .tag("provider", p)
                    .tag("model", m)
                    .tag("direction", "completion")
                    .register(meterRegistry)
                    .increment(completionTokens);
        }

        double usd = estimateCostUsd(p, m, promptTokens, completionTokens);
        if (usd > 0.0) {
            Counter.builder("gateway.cost.usd")
                    .description("Estimated upstream LLM cost in USD")
                    .tag("provider", p)
                    .tag("model", m)
                    .register(meterRegistry)
                    .increment(usd);
        }
    }

    public void recordFailover(String fromProvider, String toProvider) {
        Counter.builder("gateway.failovers")
                .description("Total provider failovers")
                .tag("from_provider", boundProvider(fromProvider))
                .tag("to_provider", boundProvider(toProvider))
                .register(meterRegistry)
                .increment();
    }

    public void ensureCircuitBreakerGauge(String providerName, CircuitBreakerRegistry registry) {
        String bounded = boundProvider(providerName);
        if ("other".equals(bounded) || !registeredBreakerGauges.add(bounded)) {
            return;
        }
        Gauge.builder("llm.gateway.circuit.breaker.state", registry, reg -> {
                    CircuitBreaker cb = reg.circuitBreaker(bounded);
                    return mapBreakerState(cb.getState());
                })
                .description("Circuit breaker state: 0=CLOSED, 1=HALF_OPEN, 2=OPEN")
                .tag("provider", bounded)
                .register(meterRegistry);
    }

    public static double mapBreakerState(CircuitBreaker.State state) {
        if (state == null) {
            return -1.0;
        }
        return switch (state) {
            case CLOSED -> 0.0;
            case HALF_OPEN -> 1.0;
            case OPEN, FORCED_OPEN -> 2.0;
            case DISABLED, METRICS_ONLY -> -1.0;
        };
    }

    public String boundProvider(String rawProvider) {
        if (rawProvider == null || rawProvider.isBlank()) {
            return "unknown";
        }
        String norm = rawProvider.trim().toLowerCase(Locale.ROOT);
        return ALLOWED_PROVIDERS.contains(norm) ? norm : "other";
    }

    public String boundModel(String rawModel) {
        if (rawModel == null || rawModel.isBlank()) {
            return "unknown";
        }
        String norm = rawModel.trim().toLowerCase(Locale.ROOT);
        return allowedModels.contains(norm) ? norm : "other";
    }

    public String boundStatus(int statusCode) {
        return switch (statusCode) {
            case 200, 400, 401, 403, 404, 413, 429, 500, 502, 503, 504 -> String.valueOf(statusCode);
            default -> {
                if (statusCode >= 200 && statusCode < 300) yield "2xx";
                if (statusCode >= 400 && statusCode < 500) yield "4xx";
                if (statusCode >= 500 && statusCode < 600) yield "5xx";
                yield "other";
            }
        };
    }

    public String boundCacheStatus(String rawCache) {
        if (rawCache == null || rawCache.isBlank()) {
            return "BYPASS";
        }
        String norm = rawCache.trim().toUpperCase(Locale.ROOT);
        return ALLOWED_CACHE_STATUSES.contains(norm) ? norm : "BYPASS";
    }

    private double estimateCostUsd(String provider, String model, int promptTokens, int completionTokens) {
        if ("cache".equals(provider) || "mock".equals(provider) || "ollama".equals(provider)) {
            return 0.0;
        }
        double[] rates = MODEL_USD_PER_1M_TOKENS.get(model);
        if (rates == null) {
            return 0.0;
        }
        return (Math.max(0, promptTokens) * rates[0] + Math.max(0, completionTokens) * rates[1]) / 1_000_000.0;
    }

    private Set<String> buildAllowedModels(GatewayProperties props) {
        Set<String> models = new HashSet<>(BASE_ALLOWED_MODELS);
        if (props != null && props.getModels() != null) {
            props.getModels().forEach((alias, targets) -> {
                if (alias != null && !alias.isBlank()) {
                    models.add(alias.trim().toLowerCase(Locale.ROOT));
                }
                if (targets != null) {
                    targets.forEach(t -> {
                        if (t.getModel() != null && !t.getModel().isBlank()) {
                            models.add(t.getModel().trim().toLowerCase(Locale.ROOT));
                        }
                    });
                }
            });
        }
        return Collections.unmodifiableSet(models);
    }
}
