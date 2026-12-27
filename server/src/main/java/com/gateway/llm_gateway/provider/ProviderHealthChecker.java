package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.config.GatewayProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks live provider health, 429 rate-limit backoff windows, and circuit breaker states.
 *
 * WHY WE NEED THIS IN ADDITION TO CIRCUIT BREAKERS:
 * - Scenario 3 (429 Rate Limit): A 429 from OpenAI shouldn't trip the outage circuit
 *   breaker, because OpenAI is up — we just hit a short-term quota. Instead, we put
 *   OpenAI into a temporary backoff window (using its Retry-After header) so requests
 *   immediately route around it until the cooldown expires.
 * - Scenario 18 (401/403 Auth Error): Marks provider DOWN for config reasons and logs
 *   an operator alert without hammering the provider with retries.
 * - Background polling (@Scheduled): Periodically probes adapter.isHealthy() so
 *   GET /admin/health/providers reflects live status even during low traffic.
 */
@Service
@Slf4j
public class ProviderHealthChecker {

    public enum HealthState {
        UP, DEGRADED, DOWN
    }

    private final List<ProviderAdapter> adapters;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final GatewayProperties gatewayProperties;

    private final Map<String, Instant> backoffUntil = new ConcurrentHashMap<>();
    private final Map<String, ProviderHealthSnapshot> snapshots = new ConcurrentHashMap<>();

    public ProviderHealthChecker(List<ProviderAdapter> adapters,
                                 CircuitBreakerRegistry circuitBreakerRegistry,
                                 GatewayProperties gatewayProperties) {
        this.adapters = adapters;
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.gatewayProperties = gatewayProperties;
    }

    @Scheduled(fixedDelayString = "${gateway.resilience.health-check-interval-ms:30000}")
    public void pollAllProviders() {
        for (ProviderAdapter adapter : adapters) {
            String providerId = adapter.getProviderId();
            try {
                boolean healthy = adapter.isHealthy();
                HealthState state = healthy ? HealthState.UP : HealthState.DOWN;
                String err = healthy ? null : "Health probe failed";
                snapshots.put(providerId, new ProviderHealthSnapshot(
                        providerId, state, Instant.now(), err));
            } catch (Exception e) {
                snapshots.put(providerId, new ProviderHealthSnapshot(
                        providerId, HealthState.DOWN, Instant.now(), e.getMessage()));
            }
        }
    }

    public boolean isBackingOff(String providerId) {
        Instant until = backoffUntil.get(providerId);
        if (until == null) {
            return false;
        }
        if (Instant.now().isAfter(until)) {
            backoffUntil.remove(providerId);
            return false;
        }
        return true;
    }

    public void markRateLimited(String providerId, Integer retryAfterSeconds) {
        long seconds = (retryAfterSeconds != null && retryAfterSeconds > 0)
                ? retryAfterSeconds
                : gatewayProperties.getResilience().getDefaultRateLimitBackoffSeconds();
        Instant until = Instant.now().plusSeconds(seconds);
        backoffUntil.put(providerId, until);
        snapshots.put(providerId, new ProviderHealthSnapshot(
                providerId, HealthState.DEGRADED, Instant.now(),
                "Rate limited (429), backing off for " + seconds + "s"));
        log.warn("Provider '{}' rate-limited (429); backing off until {}", providerId, until);
    }

    public void markConfigError(String providerId, String message) {
        snapshots.put(providerId, new ProviderHealthSnapshot(
                providerId, HealthState.DOWN, Instant.now(), "Config/auth error: " + message));
        log.error("ALERT [Operator Action Required]: Provider '{}' returned auth/config error: {}",
                providerId, message);
    }

    public void recordSuccess(String providerId) {
        backoffUntil.remove(providerId);
        snapshots.put(providerId, new ProviderHealthSnapshot(
                providerId, HealthState.UP, Instant.now(), null));
    }

    public void recordFailure(String providerId, String error) {
        snapshots.put(providerId, new ProviderHealthSnapshot(
                providerId, HealthState.DEGRADED, Instant.now(), error));
    }

    public void resetProvider(String providerId) {
        backoffUntil.remove(providerId);
        snapshots.put(providerId, new ProviderHealthSnapshot(
                providerId, HealthState.UP, Instant.now(), null));
    }

    public List<ProviderHealthView> getHealthReport() {
        return adapters.stream().map(adapter -> {
            String providerId = adapter.getProviderId();
            CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker(providerId);
            CircuitBreaker.State cbState = cb.getState();
            CircuitBreaker.Metrics metrics = cb.getMetrics();
            float failureRate = metrics.getFailureRate(); // -1 when not enough calls yet
            double normalizedErrorRate = failureRate < 0 ? 0.0 : failureRate / 100.0;

            ProviderHealthSnapshot snapshot = snapshots.get(providerId);
            HealthState status = resolveEffectiveStatus(providerId, cbState, snapshot);

            return new ProviderHealthView(
                    providerId,
                    status,
                    cbState.name(),
                    normalizedErrorRate,
                    snapshot != null ? snapshot.lastCheckedAt() : null,
                    snapshot != null ? snapshot.lastError() : null
            );
        }).toList();
    }

    private HealthState resolveEffectiveStatus(String providerId,
                                               CircuitBreaker.State cbState,
                                               ProviderHealthSnapshot snapshot) {
        if (cbState == CircuitBreaker.State.OPEN) {
            return HealthState.DOWN;
        }
        if (cbState == CircuitBreaker.State.HALF_OPEN || isBackingOff(providerId)) {
            return HealthState.DEGRADED;
        }
        return snapshot != null ? snapshot.state() : HealthState.UP;
    }

    public record ProviderHealthSnapshot(
            String providerId,
            HealthState state,
            Instant lastCheckedAt,
            String lastError
    ) {}

    public record ProviderHealthView(
            String provider,
            HealthState status,
            String circuitState,
            double errorRate1m,
            Instant lastCheckedAt,
            String lastError
    ) {}
}
