package com.gateway.llm_gateway.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.auth.ApiKeyAuthenticationFilter;
import com.gateway.llm_gateway.auth.ApiKeyService;
import com.gateway.llm_gateway.cache.CacheLookupResult;
import com.gateway.llm_gateway.cache.SemanticCacheService;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.config.ResilienceConfig;
import com.gateway.llm_gateway.controller.ChatCompletionController;
import com.gateway.llm_gateway.entity.ApiKey;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.logging.AsyncUsageLogger;
import com.gateway.llm_gateway.provider.MockProviderService;
import com.gateway.llm_gateway.provider.MockProviderService.ChaosRule;
import com.gateway.llm_gateway.provider.ModelAliasResolver;
import com.gateway.llm_gateway.provider.ProviderHealthChecker;
import com.gateway.llm_gateway.provider.ProviderRouter;
import com.gateway.llm_gateway.repository.ApiKeyRepository;
import com.gateway.llm_gateway.repository.ProviderRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class RateLimitFilterWebTest {

    private static final String RAW_KEY = "lgk_live_test_filter_key_1234567890";

    @Mock
    private ApiKeyRepository apiKeyRepository;

    @Mock
    private ProviderRepository providerRepository;

    @Mock
    private AsyncUsageLogger asyncUsageLogger;

    @Mock
    private RateLimiterService rateLimiterService;

    @Mock
    private SemanticCacheService semanticCacheService;

    private MockProviderService mockProviderService;
    private MockMvc mockMvc;
    private Tenant tenant;

    @BeforeEach
    void setUp() {
        GatewayProperties properties = new GatewayProperties();
        properties.setModels(Map.of("mock-only", List.of(new GatewayProperties.ModelTarget("mock", "mock-small"))));
        properties.getRateLimit().setMaxRequestBytes(2048);
        properties.getRateLimit().setDefaultCompletionTokens(256);

        tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .name("filter-tenant")
                .rpmLimit(60)
                .tpmLimit(10_000)
                .monthlyTokenBudget(1_000_000L)
                .build();

        ApiKeyService apiKeyService = new ApiKeyService(apiKeyRepository);
        String keyHash = apiKeyService.hashKey(RAW_KEY);
        lenient().when(apiKeyRepository.findActiveByKeyHashWithTenant(keyHash))
                .thenReturn(Optional.of(ApiKey.builder()
                        .id(UUID.randomUUID())
                        .tenant(tenant)
                        .keyHash(keyHash)
                        .keyPrefix("lgk_live_tes")
                        .label("test")
                        .active(true)
                        .build()));

        mockProviderService = new MockProviderService();
        mockProviderService.resetChaos();

        lenient().when(providerRepository.findAll()).thenReturn(List.of());
        ModelAliasResolver aliasResolver = new ModelAliasResolver(properties, providerRepository);
        ResilienceConfig resilienceConfig = new ResilienceConfig();
        CircuitBreakerRegistry cbRegistry = resilienceConfig.circuitBreakerRegistry(properties);
        ProviderHealthChecker healthChecker = new ProviderHealthChecker(List.of(mockProviderService), cbRegistry, properties);
        ProviderRouter providerRouter = new ProviderRouter(
                List.of(mockProviderService),
                aliasResolver,
                healthChecker,
                cbRegistry,
                resilienceConfig.retryRegistry(properties),
                resilienceConfig.bulkheadRegistry(properties)
        );

        lenient().when(semanticCacheService.lookup(any(), any(), any()))
                .thenReturn(CacheLookupResult.bypass());

        TokenEstimator tokenEstimator = new TokenEstimator(properties);
        ChatCompletionController controller = new ChatCompletionController(
                providerRouter, asyncUsageLogger, rateLimiterService, tokenEstimator, semanticCacheService);

        ApiKeyAuthenticationFilter authFilter = new ApiKeyAuthenticationFilter(apiKeyService);
        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        RateLimitFilter rateLimitFilter = new RateLimitFilter(
                rateLimiterService, tokenEstimator, properties, new ObjectMapper(), validator);

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addFilters(authFilter, rateLimitFilter)
                .build();
    }

    @Test
    @DisplayName("Allowed request reserves TPM, calls mock provider, reconciles usage, and emits updated headers")
    void allowedRequestReconcilesAndReturnsRateLimitHeaders() throws Exception {
        RateLimitReservation reservation = new RateLimitReservation(tenant.getId(), 110L, 10_000, false);
        RateLimitDecision allowedDecision = RateLimitDecision.allowed(
                60, 59, 10_000, 9890, false, reservation);

        when(rateLimiterService.checkAndReserve(eq(tenant), anyLong())).thenReturn(allowedDecision);
        when(rateLimiterService.reconcile(eq(tenant), eq(reservation), anyInt(), eq(false)))
                .thenAnswer(inv -> {
                    ((RateLimitReservation) inv.getArgument(1)).markReconciled();
                    return OptionalLong.of(9975L);
                });

        String body = """
                {
                  "model": "mock-only",
                  "max_tokens": 100,
                  "messages": [{"role": "user", "content": "Hello gateway!"}]
                }
                """;

        mockMvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + RAW_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(header().string("X-Gateway-Provider", "mock"))
                .andExpect(header().string("X-RateLimit-Limit-Requests", "60"))
                .andExpect(header().string("X-RateLimit-Remaining-Requests", "59"))
                .andExpect(header().string("X-RateLimit-Limit-Tokens", "10000"))
                .andExpect(header().string("X-RateLimit-Remaining-Tokens", "9975"))
                .andExpect(jsonPath("$.usage.total_tokens").isNumber());

        verify(rateLimiterService).reconcile(eq(tenant), eq(reservation), intThat(t -> t > 0), eq(false));
    }

    @Test
    @DisplayName("RPM rate-limit denial returns 429 with Retry-After, X-RateLimit-* headers, and OpenAPI Error JSON")
    void rpmDenialReturns429WithHeaders() throws Exception {
        RateLimitDecision rejected = RateLimitDecision.rejected(
                RateLimitDecision.LimitType.RPM,
                60, 0, 10_000, 10_000, 12L, false,
                "Request rate limit (RPM) exceeded for tenant filter-tenant"
        );
        when(rateLimiterService.checkAndReserve(eq(tenant), anyLong())).thenReturn(rejected);

        String body = """
                {
                  "model": "mock-only",
                  "messages": [{"role": "user", "content": "Hi"}]
                }
                """;

        mockMvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + RAW_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "12"))
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(header().string("X-RateLimit-Limit-Requests", "60"))
                .andExpect(header().string("X-RateLimit-Remaining-Requests", "0"))
                .andExpect(header().string("X-RateLimit-Limit-Tokens", "10000"))
                .andExpect(header().string("X-RateLimit-Remaining-Tokens", "10000"))
                .andExpect(jsonPath("$.error.type").value("rate_limit_exceeded"))
                .andExpect(jsonPath("$.error.code").value("rpm_limit_exceeded"))
                .andExpect(jsonPath("$.error.retry_after_seconds").value(12))
                .andExpect(jsonPath("$.error.request_id").isNotEmpty());
    }

    @Test
    @DisplayName("Monthly budget exhaustion returns 429 quota_exceeded")
    void monthlyBudgetExhaustedReturnsQuotaExceeded() throws Exception {
        RateLimitDecision rejected = RateLimitDecision.rejected(
                RateLimitDecision.LimitType.MONTHLY_BUDGET,
                60, 60, 10_000, 0, 3600L, false,
                "Monthly token budget exhausted for tenant filter-tenant"
        );
        when(rateLimiterService.checkAndReserve(eq(tenant), anyLong())).thenReturn(rejected);

        String body = """
                {
                  "model": "mock-only",
                  "messages": [{"role": "user", "content": "Hi"}]
                }
                """;

        mockMvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + RAW_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "3600"))
                .andExpect(jsonPath("$.error.type").value("quota_exceeded"))
                .andExpect(jsonPath("$.error.code").value("monthly_budget_exceeded"));
    }

    @Test
    @DisplayName("Validation runs before rate limiting so invalid prompts return 400 without consuming quota")
    void validationRunsBeforeRateLimiting() throws Exception {
        String invalidBody = """
                {
                  "model": "mock-only",
                  "messages": []
                }
                """;

        mockMvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + RAW_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(invalidBody))
                .andExpect(status().isBadRequest())
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.error.type").value("invalid_request"));

        verifyNoInteractions(rateLimiterService);
    }

    @Test
    @DisplayName("Oversized request payload returns 413 payload_too_large before rate limiting")
    void oversizedPayloadReturns413() throws Exception {
        String hugeContent = "x".repeat(3000);
        String oversizedBody = "{\"model\":\"mock-only\",\"messages\":[{\"role\":\"user\",\"content\":\""
                + hugeContent + "\"}]}";

        mockMvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + RAW_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(oversizedBody))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error.type").value("payload_too_large"));

        verifyNoInteractions(rateLimiterService);
    }

    @Test
    @DisplayName("Provider failure refunds full TPM reservation")
    void providerFailureRefundsFullReservation() throws Exception {
        mockProviderService.configureChaos(new ChaosRule(0, 503, 15, -1, false, false));

        RateLimitReservation reservation = new RateLimitReservation(tenant.getId(), 110L, 10_000, false);
        RateLimitDecision allowedDecision = RateLimitDecision.allowed(
                60, 59, 10_000, 9890, false, reservation);
        when(rateLimiterService.checkAndReserve(eq(tenant), anyLong())).thenReturn(allowedDecision);
        when(rateLimiterService.refundAll(eq(tenant), eq(reservation)))
                .thenAnswer(inv -> {
                    ((RateLimitReservation) inv.getArgument(1)).markReconciled();
                    return OptionalLong.of(10_000L);
                });

        String body = """
                {
                  "model": "mock-only",
                  "max_tokens": 100,
                  "messages": [{"role": "user", "content": "Will fail"}]
                }
                """;

        mockMvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + RAW_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("X-RateLimit-Remaining-Tokens", "10000"));

        verify(rateLimiterService).refundAll(tenant, reservation);
    }

    @Test
    @DisplayName("Streaming SSE completion emits X-RateLimit-* headers and reconciles estimated stream usage")
    void streamingReconcilesStreamedTokens() throws Exception {
        RateLimitReservation reservation = new RateLimitReservation(tenant.getId(), 110L, 10_000, false);
        RateLimitDecision allowedDecision = RateLimitDecision.allowed(
                60, 59, 10_000, 9890, false, reservation);
        when(rateLimiterService.checkAndReserve(eq(tenant), anyLong())).thenReturn(allowedDecision);
        when(rateLimiterService.reconcile(eq(tenant), eq(reservation), anyInt(), eq(false)))
                .thenAnswer(inv -> {
                    ((RateLimitReservation) inv.getArgument(1)).markReconciled();
                    return OptionalLong.of(9970L);
                });

        String body = """
                {
                  "model": "mock-only",
                  "stream": true,
                  "max_tokens": 100,
                  "messages": [{"role": "user", "content": "Stream tokens"}]
                }
                """;

        mockMvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + RAW_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Limit-Requests", "60"))
                .andExpect(header().string("X-RateLimit-Remaining-Requests", "59"));

        ArgumentCaptor<Integer> actualTokensCaptor = ArgumentCaptor.forClass(Integer.class);
        verify(rateLimiterService).reconcile(eq(tenant), eq(reservation), actualTokensCaptor.capture(), eq(false));
        assertTrue(actualTokensCaptor.getValue() > 0);

        ArgumentCaptor<AsyncUsageLogger.LogEntry> logCaptor = ArgumentCaptor.forClass(AsyncUsageLogger.LogEntry.class);
        verify(asyncUsageLogger).log(logCaptor.capture());
        assertTrue(logCaptor.getValue().promptTokens() > 0);
        assertTrue(logCaptor.getValue().completionTokens() > 0);
    }
}
