package com.gateway.llm_gateway.config;

import com.gateway.llm_gateway.provider.ProviderException;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Configures per-provider Resilience4j registries:
 *
 * 1. CircuitBreakerRegistry:
 *    - Opens when >= 50% of calls fail across a sliding window of 20 calls.
 *    - Waits 30s in OPEN state before letting 3 probe calls through (HALF_OPEN).
 *    - Ignores client 400 errors so malformed user prompts never trip provider breakers.
 *
 * 2. RetryRegistry:
 *    - Retries at most ONCE with jittered exponential backoff (e.g. 75-225ms)
 *      to prevent synchronized retry storms across virtual threads.
 *    - Retries ONLY transient TIMEOUT and SERVER_ERROR (5xx) exceptions.
 *      Does NOT retry 429 (fails over immediately) or 400/401/403.
 *
 * 3. BulkheadRegistry:
 *    - Semaphore-based concurrency cap per provider so a burst of virtual threads
 *      cannot overwhelm an upstream provider or exhaust connection pools.
 *    - Uses Semaphore (never synchronized), making it safe for Java 21 virtual threads.
 */
@Configuration
public class ResilienceConfig {

    @Bean
    public CircuitBreakerRegistry circuitBreakerRegistry(GatewayProperties properties) {
        GatewayProperties.Resilience cfg = properties.getResilience();

        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(cfg.getSlidingWindowSize())
                .minimumNumberOfCalls(cfg.getMinimumNumberOfCalls())
                .failureRateThreshold(cfg.getFailureRateThreshold())
                .waitDurationInOpenState(Duration.ofSeconds(cfg.getWaitDurationInOpenStateSeconds()))
                .permittedNumberOfCallsInHalfOpenState(cfg.getPermittedCallsInHalfOpenState())
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(throwable -> {
                    if (throwable instanceof ProviderException pe) {
                        return pe.countsTowardCircuitBreaker();
                    }
                    return true;
                })
                .build();

        return CircuitBreakerRegistry.of(cbConfig);
    }

    @Bean
    public RetryRegistry retryRegistry(GatewayProperties properties) {
        GatewayProperties.Resilience cfg = properties.getResilience();

        IntervalFunction jitterBackoff = IntervalFunction.ofExponentialRandomBackoff(
                cfg.getRetryWaitDurationMs(),
                2.0,
                cfg.getRetryJitterFactor()
        );

        RetryConfig retryConfig = RetryConfig.custom()
                .maxAttempts(cfg.getRetryMaxAttempts())
                .intervalFunction(jitterBackoff)
                .retryOnException(throwable ->
                        throwable instanceof ProviderException pe && pe.isRetrySameProvider())
                .build();

        return RetryRegistry.of(retryConfig);
    }

    @Bean
    public BulkheadRegistry bulkheadRegistry(GatewayProperties properties) {
        GatewayProperties.Resilience cfg = properties.getResilience();

        BulkheadConfig bulkheadConfig = BulkheadConfig.custom()
                .maxConcurrentCalls(cfg.getBulkheadMaxConcurrentCalls())
                .maxWaitDuration(Duration.ofMillis(cfg.getBulkheadMaxWaitMs()))
                .build();

        return BulkheadRegistry.of(bulkheadConfig);
    }
}
