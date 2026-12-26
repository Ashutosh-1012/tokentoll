package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.config.GatewayProperties.ModelTarget;
import com.gateway.llm_gateway.config.ResilienceConfig;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.provider.MockProviderService.ChaosRule;
import com.gateway.llm_gateway.provider.ProviderException.ErrorCategory;
import com.gateway.llm_gateway.repository.ProviderRepository;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Chaos and failure-scenario tests covering Phase 3 scenarios 1-6 and 13
 * from docs/security-and-failure-scenarios.md.
 */
@ExtendWith(MockitoExtension.class)
class ProviderRouterChaosTest {

    @Mock
    private ProviderRepository providerRepository;

    @Mock
    private ProviderAdapter primaryAdapter;

    private MockProviderService backupMock;
    private CircuitBreakerRegistry cbRegistry;
    private ProviderHealthChecker healthChecker;
    private ProviderRouter router;

    @BeforeEach
    void setUp() {
        GatewayProperties props = new GatewayProperties();
        props.setModels(Map.of(
                "default-small", List.of(
                        new ModelTarget("openai", "gpt-4o-mini"),
                        new ModelTarget("mock", "mock-small")
                )
        ));
        // Tighter thresholds for fast deterministic unit chaos tests
        props.getResilience().setSlidingWindowSize(4);
        props.getResilience().setMinimumNumberOfCalls(3);
        props.getResilience().setFailureRateThreshold(50.0f);
        props.getResilience().setWaitDurationInOpenStateSeconds(30);
        props.getResilience().setPermittedCallsInHalfOpenState(2);
        props.getResilience().setRetryMaxAttempts(2);
        props.getResilience().setRetryWaitDurationMs(10);
        props.getResilience().setRetryJitterFactor(0.1);

        ResilienceConfig resilienceConfig = new ResilienceConfig();
        cbRegistry = resilienceConfig.circuitBreakerRegistry(props);
        RetryRegistry retryRegistry = resilienceConfig.retryRegistry(props);
        BulkheadRegistry bulkheadRegistry = resilienceConfig.bulkheadRegistry(props);

        backupMock = new MockProviderService();
        backupMock.resetChaos();

        lenient().when(primaryAdapter.getProviderId()).thenReturn("openai");
        when(providerRepository.findAll()).thenReturn(List.of());

        ModelAliasResolver resolver = new ModelAliasResolver(props, providerRepository);
        List<ProviderAdapter> adapters = List.of(primaryAdapter, backupMock);
        healthChecker = new ProviderHealthChecker(adapters, cbRegistry, props);
        router = new ProviderRouter(adapters, resolver, healthChecker, cbRegistry, retryRegistry, bulkheadRegistry);
    }

    private ChatCompletionRequest sampleRequest() {
        return ChatCompletionRequest.builder()
                .model("default-small")
                .messages(List.of(ChatMessage.builder().role("user").content("ping").build()))
                .build();
    }

    @Test
    @DisplayName("Scenario 1: Primary times out -> jittered retry once -> succeeds on attempt 2 with 0 failovers")
    void scenario1TimeoutRecoversOnRetry() {
        AtomicInteger calls = new AtomicInteger(0);
        when(primaryAdapter.complete(any(), anyString())).thenAnswer(inv -> {
            if (calls.incrementAndGet() == 1) {
                throw new ProviderException("openai", 504, "Simulated timeout", ErrorCategory.TIMEOUT, null, null);
            }
            return backupMock.complete(inv.getArgument(0), "gpt-4o-mini");
        });

        ProviderRouter.RouteResult<ChatCompletionResponse> result = router.route(sampleRequest());

        assertEquals("openai", result.providerId());
        assertEquals(0, result.failovers());
        assertEquals(2, calls.get());
    }

    @Test
    @DisplayName("Scenario 2: Primary returns 503 -> retries once, fails over, and opens circuit breaker")
    void scenario2ServerErrorFailsOverAndTripsCircuitBreaker() {
        when(primaryAdapter.complete(any(), anyString()))
                .thenThrow(new ProviderException("openai", 503, "Service Unavailable"));

        // 3 calls reach minimumNumberOfCalls=3 with 100% failure rate -> breaker opens
        for (int i = 0; i < 3; i++) {
            ProviderRouter.RouteResult<ChatCompletionResponse> result = router.route(sampleRequest());
            assertEquals("mock", result.providerId());
            assertEquals(1, result.failovers());
        }

        CircuitBreaker breaker = cbRegistry.circuitBreaker("openai");
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());

        // 4th call skips primary immediately without calling it again
        clearInvocations(primaryAdapter);
        ProviderRouter.RouteResult<ChatCompletionResponse> nextResult = router.route(sampleRequest());
        assertEquals("mock", nextResult.providerId());
        verify(primaryAdapter, never()).complete(any(), anyString());
    }

    @Test
    @DisplayName("Scenario 3: Primary returns 429 -> no same-provider retry, fails over & backs off")
    void scenario3RateLimitDoesNotRetryAndBacksOff() {
        when(primaryAdapter.complete(any(), anyString()))
                .thenThrow(new ProviderException("openai", 429, "Rate limit hit", ErrorCategory.RATE_LIMITED, 10, null));

        ProviderRouter.RouteResult<ChatCompletionResponse> result = router.route(sampleRequest());

        // Must fail over immediately with only 1 attempt on primary (no retry storm)
        verify(primaryAdapter, times(1)).complete(any(), anyString());
        assertEquals("mock", result.providerId());
        assertEquals(1, result.failovers());
        assertTrue(healthChecker.isBackingOff("openai"));

        // Subsequent request skips backed-off primary altogether
        clearInvocations(primaryAdapter);
        ProviderRouter.RouteResult<ChatCompletionResponse> secondResult = router.route(sampleRequest());
        assertEquals("mock", secondResult.providerId());
        verify(primaryAdapter, never()).complete(any(), anyString());
    }

    @Test
    @DisplayName("Scenario 4: All providers down -> throws 503 with Retry-After")
    void scenario4AllProvidersDownThrows503() {
        when(primaryAdapter.complete(any(), anyString()))
                .thenThrow(new ProviderException("openai", 503, "Primary down"));
        backupMock.configureChaos(new ChaosRule(0, 503, null, -1, false, false));

        ProviderException thrown = assertThrows(ProviderException.class, () -> router.route(sampleRequest()));

        assertEquals(503, thrown.getStatusCode());
        assertEquals(30, thrown.getRetryAfterSeconds());
    }

    @Test
    @DisplayName("Scenario 5: Streaming fails before first chunk -> fails over transparently to backup")
    void scenario5StreamingFailoverBeforeFirstChunk() {
        doThrow(new ProviderException("openai", 503, "Upstream stream down"))
                .when(primaryAdapter).stream(any(), anyString(), any());

        StreamTarget target = new StreamTarget(new SseEmitter(10_000L));
        ProviderRouter.RouteResult<Void> result = router.routeStream(sampleRequest(), target);

        assertEquals("mock", result.providerId());
        assertEquals(1, result.failovers());
        assertTrue(target.hasSentFirstChunk());
    }

    @Test
    @DisplayName("Scenario 6: Mid-stream failure after chunk 1 does NOT fail over")
    void scenario6MidStreamFailureDoesNotFailOver() {
        doAnswer(inv -> {
            StreamTarget target = inv.getArgument(2);
            target.sendChunk("first-token");
            throw new ProviderException("openai", 502, "Connection reset mid-stream");
        }).when(primaryAdapter).stream(any(), anyString(), any());

        StreamTarget target = new StreamTarget(new SseEmitter(10_000L));
        ProviderRouter.RouteResult<Void> result = router.routeStream(sampleRequest(), target);

        // Stayed on openai; did not stitch mock response after chunk 1
        assertEquals("openai", result.providerId());
        assertEquals(0, result.failovers());
        assertTrue(target.hasSentFirstChunk());
    }

    @Test
    @DisplayName("Scenario 13: Half-open probe succeeds -> breaker recovers to CLOSED")
    void scenario13HalfOpenRecovery() {
        when(primaryAdapter.complete(any(), anyString()))
                .thenThrow(new ProviderException("openai", 503, "Temporary outage"));

        for (int i = 0; i < 3; i++) {
            router.route(sampleRequest());
        }
        CircuitBreaker breaker = cbRegistry.circuitBreaker("openai");
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());

        // Simulate wait duration elapsed -> HALF_OPEN, and primary recovers
        breaker.transitionToHalfOpenState();
        reset(primaryAdapter);
        when(primaryAdapter.complete(any(), anyString()))
                .thenAnswer(inv -> backupMock.complete(inv.getArgument(0), "gpt-4o-mini"));

        // 2 permitted probe calls succeed -> breaker transitions back to CLOSED
        router.route(sampleRequest());
        router.route(sampleRequest());
        assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
    }

    @Test
    @DisplayName("Client 400 BAD_REQUEST does not fail over and does not trip circuit breaker")
    void badRequestDoesNotFailOver() {
        when(primaryAdapter.complete(any(), anyString()))
                .thenThrow(new ProviderException("openai", 400, "Invalid message role"));

        ProviderException ex = assertThrows(ProviderException.class, () -> router.route(sampleRequest()));

        assertEquals(400, ex.getStatusCode());
        assertEquals(ErrorCategory.BAD_REQUEST, ex.getCategory());
        assertEquals(CircuitBreaker.State.CLOSED, cbRegistry.circuitBreaker("openai").getState());
    }
}
