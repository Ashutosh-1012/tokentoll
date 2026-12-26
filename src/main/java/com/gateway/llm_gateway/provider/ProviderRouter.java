package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.config.GatewayProperties.ModelTarget;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.observability.GatewayMetricsService;
import com.gateway.llm_gateway.observability.GatewayTracing;
import com.gateway.llm_gateway.provider.ProviderException.ErrorCategory;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Routes chat completion requests across candidate providers with Resilience4j
 * circuit breakers, jittered retries, bulkheads, rate-limit backoff, and failover.
 *
 * ROUTING FLOW (component-design.md Section 5):
 * 1. Resolve ordered (provider, upstreamModel) candidates for the requested model/alias.
 * 2. Skip candidates that are in 429 rate-limit backoff, have an OPEN circuit breaker,
 *    or whose bulkhead concurrency cap is saturated.
 * 3. Execute sync call wrapped in Resilience4j Retry (1 jittered retry on 5xx/timeout).
 * 4. On retryable error, record metrics/state, increment failoverCount, and try next provider.
 * 5. On non-retryable error (400 BAD_REQUEST), fail fast without failing over.
 * 6. For streaming, fail over ONLY before the first SSE chunk is sent to the client.
 */
@Service
@Slf4j
public class ProviderRouter {

    private final Map<String, ProviderAdapter> adaptersById;
    private final ModelAliasResolver modelAliasResolver;
    private final ProviderHealthChecker healthChecker;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final RetryRegistry retryRegistry;
    private final BulkheadRegistry bulkheadRegistry;
    private final GatewayMetricsService metricsService;
    private final GatewayTracing gatewayTracing;

    public ProviderRouter(List<ProviderAdapter> adapters,
                          ModelAliasResolver modelAliasResolver,
                          ProviderHealthChecker healthChecker,
                          CircuitBreakerRegistry circuitBreakerRegistry,
                          RetryRegistry retryRegistry,
                          BulkheadRegistry bulkheadRegistry) {
        this(adapters, modelAliasResolver, healthChecker, circuitBreakerRegistry,
                retryRegistry, bulkheadRegistry, GatewayMetricsService.noop(), GatewayTracing.noop());
    }

    @Autowired
    public ProviderRouter(List<ProviderAdapter> adapters,
                          ModelAliasResolver modelAliasResolver,
                          ProviderHealthChecker healthChecker,
                          CircuitBreakerRegistry circuitBreakerRegistry,
                          RetryRegistry retryRegistry,
                          BulkheadRegistry bulkheadRegistry,
                          GatewayMetricsService metricsService,
                          GatewayTracing gatewayTracing) {
        this.adaptersById = adapters.stream()
                .collect(Collectors.toMap(ProviderAdapter::getProviderId, Function.identity(), (a, b) -> a));
        this.modelAliasResolver = modelAliasResolver;
        this.healthChecker = healthChecker;
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.retryRegistry = retryRegistry;
        this.bulkheadRegistry = bulkheadRegistry;
        this.metricsService = metricsService != null ? metricsService : GatewayMetricsService.noop();
        this.gatewayTracing = gatewayTracing != null ? gatewayTracing : GatewayTracing.noop();

        log.info("ProviderRouter initialized with adapters: {}", adaptersById.keySet());
    }

    public RouteResult<ChatCompletionResponse> route(ChatCompletionRequest request) {
        return route(request, null);
    }

    public RouteResult<ChatCompletionResponse> route(ChatCompletionRequest request, String routingStrategyOverride) {
        List<ModelTarget> candidates = modelAliasResolver.resolveCandidates(request.getModel(), routingStrategyOverride);
        int failovers = 0;
        String lastFailedProvider = null;
        ProviderException lastException = null;

        for (ModelTarget target : candidates) {
            String providerId = target.getProvider();
            ProviderAdapter adapter = adaptersById.get(providerId);
            if (adapter == null) {
                continue;
            }
            if (healthChecker.isBackingOff(providerId)) {
                log.debug("Skipping provider '{}': currently in 429 backoff", providerId);
                continue;
            }

            CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker(providerId);
            if (!cb.tryAcquirePermission()) {
                log.debug("Skipping provider '{}': circuit breaker is OPEN", providerId);
                continue;
            }

            Bulkhead bulkhead = bulkheadRegistry.bulkhead(providerId);
            if (!bulkhead.tryAcquirePermission()) {
                cb.releasePermission();
                log.warn("Skipping provider '{}': bulkhead saturated", providerId);
                continue;
            }

            if (lastFailedProvider != null) {
                metricsService.recordFailover(lastFailedProvider, providerId);
            }

            long startNanos = System.nanoTime();
            try {
                Retry retry = retryRegistry.retry(providerId);
                ChatCompletionResponse response = gatewayTracing.inSpan(
                        "provider_call",
                        Map.of("provider", metricsService.boundProvider(providerId),
                                "model", metricsService.boundModel(target.getModel())),
                        () -> Retry.decorateSupplier(
                                retry, () -> adapter.complete(request, target.getModel())
                        ).get()
                );

                cb.onSuccess(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
                healthChecker.recordSuccess(providerId);
                return new RouteResult<>(response, providerId, failovers);

            } catch (Exception ex) {
                ProviderException pe = unwrap(providerId, ex);
                handleAttemptFailure(providerId, cb, System.nanoTime() - startNanos, pe);

                if (!pe.isRetryable()) {
                    throw pe; // Client 400 error: never fail over
                }
                lastException = pe;
                lastFailedProvider = providerId;
                failovers++;
            } finally {
                bulkhead.onComplete();
            }
        }

        throw new ProviderException(
                "all",
                503,
                "All providers for model '" + request.getModel() + "' are unavailable"
                        + (lastException != null ? ". Last error: " + lastException.getMessage() : ""),
                ErrorCategory.SERVER_ERROR,
                30,
                lastException
        );
    }

    public RouteResult<Void> routeStream(ChatCompletionRequest request, StreamTarget target) {
        return routeStream(request, target, null);
    }

    public RouteResult<Void> routeStream(ChatCompletionRequest request,
                                         StreamTarget target,
                                         String routingStrategyOverride) {
        List<ModelTarget> candidates = modelAliasResolver.resolveCandidates(request.getModel(), routingStrategyOverride);
        int failovers = 0;
        String lastFailedProvider = null;

        for (ModelTarget candidate : candidates) {
            String providerId = candidate.getProvider();
            ProviderAdapter adapter = adaptersById.get(providerId);
            if (adapter == null || healthChecker.isBackingOff(providerId)) {
                continue;
            }

            CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker(providerId);
            if (!cb.tryAcquirePermission()) {
                log.debug("Skipping streaming provider '{}': circuit breaker is OPEN", providerId);
                continue;
            }

            Bulkhead bulkhead = bulkheadRegistry.bulkhead(providerId);
            if (!bulkhead.tryAcquirePermission()) {
                cb.releasePermission();
                log.warn("Skipping streaming provider '{}': bulkhead saturated", providerId);
                continue;
            }

            if (lastFailedProvider != null) {
                metricsService.recordFailover(lastFailedProvider, providerId);
            }

            long startNanos = System.nanoTime();
            try {
                gatewayTracing.inSpan(
                        "provider_call",
                        Map.of("provider", metricsService.boundProvider(providerId),
                                "model", metricsService.boundModel(candidate.getModel()),
                                "stream", "true"),
                        () -> adapter.stream(request, candidate.getModel(), target)
                );
                cb.onSuccess(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
                healthChecker.recordSuccess(providerId);
                return new RouteResult<>(null, providerId, failovers);

            } catch (Exception ex) {
                ProviderException pe = unwrap(providerId, ex);
                handleAttemptFailure(providerId, cb, System.nanoTime() - startNanos, pe);

                // Critical streaming boundary: once any chunk was delivered, never fail over
                if (target.hasSentFirstChunk() || !pe.isRetryable()) {
                    target.failMidStream(pe.getMessage());
                    return new RouteResult<>(null, providerId, failovers);
                }
                lastFailedProvider = providerId;
                failovers++;
            } finally {
                bulkhead.onComplete();
            }
        }

        throw new ProviderException(
                "all",
                503,
                "All streaming providers for model '" + request.getModel() + "' are unavailable",
                ErrorCategory.SERVER_ERROR,
                30,
                null
        );
    }

    /** Legacy convenience overload for callers passing raw SseEmitter. */
    public RouteResult<Void> routeStream(ChatCompletionRequest request, SseEmitter emitter) {
        return routeStream(request, new StreamTarget(emitter));
    }

    private void handleAttemptFailure(String providerId,
                                      CircuitBreaker cb,
                                      long elapsedNanos,
                                      ProviderException pe) {
        if (pe.countsTowardCircuitBreaker()) {
            cb.onError(elapsedNanos, TimeUnit.NANOSECONDS, pe);
            healthChecker.recordFailure(providerId, pe.getMessage());
        } else {
            cb.releasePermission();
        }

        if (pe.getCategory() == ErrorCategory.RATE_LIMITED) {
            healthChecker.markRateLimited(providerId, pe.getRetryAfterSeconds());
        } else if (pe.getCategory() == ErrorCategory.AUTH_CONFIG) {
            healthChecker.markConfigError(providerId, pe.getMessage());
        }

        log.warn("Provider '{}' failed (category={}, status={}): {}",
                providerId, pe.getCategory(), pe.getStatusCode(), pe.getMessage());
    }

    private ProviderException unwrap(String providerId, Exception ex) {
        if (ex instanceof ProviderException pe) {
            return pe;
        }
        if (ex.getCause() instanceof ProviderException pe) {
            return pe;
        }
        return new ProviderException(providerId, 503, ex.getMessage(), ex);
    }

    public record RouteResult<T>(T response, String providerId, int failovers) {}
}
