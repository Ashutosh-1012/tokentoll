package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.auth.TenantContext;
import com.gateway.llm_gateway.cache.CacheLookupResult;
import com.gateway.llm_gateway.cache.SemanticCacheService;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.idempotency.IdempotencyService;
import com.gateway.llm_gateway.idempotency.IdempotencyService.ClaimResult;
import com.gateway.llm_gateway.idempotency.IdempotencyService.StoredRecord;
import com.gateway.llm_gateway.logging.AsyncUsageLogger;
import com.gateway.llm_gateway.observability.GatewayMetricsService;
import com.gateway.llm_gateway.observability.GatewayTracing;
import com.gateway.llm_gateway.provider.ProviderException;
import com.gateway.llm_gateway.provider.ProviderRouter;
import com.gateway.llm_gateway.ratelimit.RateLimitFilter;
import com.gateway.llm_gateway.ratelimit.RateLimitReservation;
import com.gateway.llm_gateway.ratelimit.RateLimiterService;
import com.gateway.llm_gateway.ratelimit.TokenEstimator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatCompletionIdempotencyControllerTest {

    @Mock private ProviderRouter providerRouter;
    @Mock private AsyncUsageLogger asyncUsageLogger;
    @Mock private RateLimiterService rateLimiterService;
    @Mock private TokenEstimator tokenEstimator;
    @Mock private SemanticCacheService semanticCacheService;
    @Mock private IdempotencyService idempotencyService;

    private ChatCompletionController controller;
    private Tenant tenant;
    private RateLimitReservation reservation;

    @BeforeEach
    void setUp() {
        controller = new ChatCompletionController(
                providerRouter, asyncUsageLogger, rateLimiterService, tokenEstimator,
                semanticCacheService, GatewayMetricsService.noop(), GatewayTracing.noop(),
                idempotencyService
        );
        tenant = Tenant.builder().id(UUID.randomUUID()).name("acme").rpmLimit(60).tpmLimit(40000).build();
        TenantContext.setTenant(tenant);
        reservation = new RateLimitReservation(tenant.getId(), 100L, 40000, false);
        lenient().when(rateLimiterService.refundAll(any(), any())).thenReturn(OptionalLong.of(40000));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private ChatCompletionRequest sampleRequest() {
        return ChatCompletionRequest.builder()
                .model("mock-only")
                .messages(List.of(ChatMessage.builder().role("user").content("Hi").build()))
                .temperature(0.0)
                .build();
    }

    private MockHttpServletRequest httpRequest() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(RateLimitFilter.REQUEST_ID_ATTR, "req_idem_1");
        req.setAttribute(RateLimitFilter.RESERVATION_ATTR, reservation);
        return req;
    }

    @Test
    void replayReturnsStoredResponseRefundsReservationAndSkipsProvider() {
        ChatCompletionResponse saved = ChatCompletionResponse.builder().id("chatcmpl-saved").model("mock-only").build();
        StoredRecord record = new StoredRecord("COMPLETED", "h", saved, "mock", "MISS", null, 0);
        when(idempotencyService.begin(eqTenant(), eqKey(), any())).thenReturn(ClaimResult.replay("idem-1", record));

        ResponseEntity<?> res = controller.createChatCompletion(
                sampleRequest(), null, null, "idem-1", httpRequest(), new MockHttpServletResponse());

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        assertThat(res.getHeaders().getFirst("X-Idempotency-Replayed")).isEqualTo("true");
        assertThat(res.getHeaders().getFirst("Idempotency-Key")).isEqualTo("idem-1");
        assertThat(((ChatCompletionResponse) res.getBody()).getId()).isEqualTo("chatcmpl-saved");
        verify(rateLimiterService).refundAll(tenant, reservation);
        verify(providerRouter, never()).route(any(), any());
        verify(asyncUsageLogger, never()).log(any());
    }

    @Test
    void mismatchReturns422AndRefundsReservation() {
        when(idempotencyService.begin(any(), any(), any())).thenReturn(ClaimResult.mismatch("idem-1"));

        ResponseEntity<?> res = controller.createChatCompletion(
                sampleRequest(), null, null, "idem-1", httpRequest(), new MockHttpServletResponse());

        assertThat(res.getStatusCode().value()).isEqualTo(422);
        verify(rateLimiterService).refundAll(tenant, reservation);
        verify(providerRouter, never()).route(any(), any());
    }

    @Test
    void conflictReturns409WithRetryAfterAndRefundsReservation() {
        when(idempotencyService.begin(any(), any(), any())).thenReturn(ClaimResult.conflict("idem-1"));

        ResponseEntity<?> res = controller.createChatCompletion(
                sampleRequest(), null, null, "idem-1", httpRequest(), new MockHttpServletResponse());

        assertThat(res.getStatusCode().value()).isEqualTo(409);
        assertThat(res.getHeaders().getFirst("Retry-After")).isEqualTo("1");
        verify(rateLimiterService).refundAll(tenant, reservation);
    }

    @Test
    void providerErrorReleasesInProgressIdempotencyKey() {
        when(idempotencyService.begin(any(), any(), any()))
                .thenReturn(ClaimResult.acquired("idem:t:k", "hash", "k"));
        when(semanticCacheService.lookup(any(), any(), any()))
                .thenReturn(CacheLookupResult.bypass());
        when(providerRouter.route(any(), any()))
                .thenThrow(new ProviderException("mock", 503, "boom"));

        ResponseEntity<?> res = controller.createChatCompletion(
                sampleRequest(), null, null, "k", httpRequest(), new MockHttpServletResponse());

        assertThat(res.getStatusCode().value()).isEqualTo(503);
        verify(idempotencyService).release("idem:t:k");
    }

    private Tenant eqTenant() {
        return org.mockito.ArgumentMatchers.eq(tenant);
    }

    private String eqKey() {
        return org.mockito.ArgumentMatchers.eq("idem-1");
    }
}
