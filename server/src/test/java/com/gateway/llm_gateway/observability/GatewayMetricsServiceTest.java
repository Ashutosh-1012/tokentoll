package com.gateway.llm_gateway.observability;

import com.gateway.llm_gateway.config.GatewayProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayMetricsServiceTest {

    private SimpleMeterRegistry meterRegistry;
    private CircuitBreakerRegistry cbRegistry;
    private GatewayMetricsService metricsService;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        cbRegistry = CircuitBreakerRegistry.ofDefaults();
        GatewayProperties props = new GatewayProperties();
        metricsService = new GatewayMetricsService(meterRegistry, props, cbRegistry);
    }

    @Test
    void enforcesBoundedTagCardinalityForArbitraryInputs() {
        metricsService.recordRequest("evil-provider-xyz", "attacker-model-999", 200, "HIT", 12);
        metricsService.recordRequest("evil-provider-abc", "attacker-model-888", 418, "INVALID", 18);

        Counter reqOther = meterRegistry.find("llm.gateway.requests")
                .tags("provider", "other", "model", "other", "status", "200", "cache", "HIT")
                .counter();
        assertThat(reqOther).isNotNull();
        assertThat(reqOther.count()).isEqualTo(1.0);

        Counter req4xx = meterRegistry.find("llm.gateway.requests")
                .tags("provider", "other", "model", "other", "status", "4xx", "cache", "BYPASS")
                .counter();
        assertThat(req4xx).isNotNull();
        assertThat(req4xx.count()).isEqualTo(1.0);

        Timer latencyTimer = meterRegistry.find("llm.gateway.latency")
                .tags("provider", "other", "model", "other", "cache", "HIT")
                .timer();
        assertThat(latencyTimer).isNotNull();
        assertThat(latencyTimer.count()).isEqualTo(1L);
    }

    @Test
    void recordsTokensAndEstimatedUsdCost() {
        metricsService.recordTokenUsage("openai", "gpt-4o-mini", 1_000_000, 500_000);
        metricsService.recordTokenUsage("mock", "mock-small", 100, 50);

        Counter prompt = meterRegistry.find("llm.gateway.token.usage")
                .tags("provider", "openai", "model", "gpt-4o-mini", "direction", "prompt")
                .counter();
        Counter completion = meterRegistry.find("llm.gateway.token.usage")
                .tags("provider", "openai", "model", "gpt-4o-mini", "direction", "completion")
                .counter();
        Counter usd = meterRegistry.find("gateway.cost.usd")
                .tags("provider", "openai", "model", "gpt-4o-mini")
                .counter();

        assertThat(prompt).isNotNull();
        assertThat(prompt.count()).isEqualTo(1_000_000.0);
        assertThat(completion).isNotNull();
        assertThat(completion.count()).isEqualTo(500_000.0);
        assertThat(usd).isNotNull();
        // gpt-4o-mini: $0.15/1M prompt + $0.60/1M completion * 0.5M = $0.45
        assertThat(usd.count()).isCloseTo(0.45, org.assertj.core.data.Offset.offset(0.001));

        assertThat(meterRegistry.find("gateway.cost.usd").tag("provider", "mock").counter()).isNull();
    }

    @Test
    void recordsFailoverCounterAndLiveCircuitBreakerStateGauge() {
        metricsService.recordFailover("openai", "ollama");
        Counter failover = meterRegistry.find("gateway.failovers")
                .tags("from_provider", "openai", "to_provider", "ollama")
                .counter();
        assertThat(failover).isNotNull();
        assertThat(failover.count()).isEqualTo(1.0);

        CircuitBreaker cb = cbRegistry.circuitBreaker("openai");
        Gauge gauge = meterRegistry.find("llm.gateway.circuit.breaker.state")
                .tag("provider", "openai")
                .gauge();
        assertThat(gauge).isNotNull();
        assertThat(gauge.value()).isEqualTo(0.0);

        cb.transitionToOpenState();
        assertThat(gauge.value()).isEqualTo(2.0);

        cb.transitionToHalfOpenState();
        assertThat(gauge.value()).isEqualTo(1.0);

        cb.transitionToClosedState();
        assertThat(gauge.value()).isEqualTo(0.0);
    }
}
