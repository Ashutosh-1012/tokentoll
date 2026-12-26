package com.gateway.llm_gateway.hardening;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.anomaly.AnomalyAlert;
import com.gateway.llm_gateway.anomaly.AnomalyDetectionService;
import com.gateway.llm_gateway.anomaly.UsageEvent;
import com.gateway.llm_gateway.cache.CacheLookupResult;
import com.gateway.llm_gateway.cache.EmbeddingClient;
import com.gateway.llm_gateway.cache.SemanticCacheService;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.config.GatewayProperties.ModelTarget;
import com.gateway.llm_gateway.controller.GlobalExceptionHandler;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.entity.Provider;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.incident.SensitiveDataRedactor;
import com.gateway.llm_gateway.provider.ModelAliasResolver;
import com.gateway.llm_gateway.provider.StreamTarget;
import com.gateway.llm_gateway.ratelimit.CachedBodyHttpServletRequest;
import com.gateway.llm_gateway.ratelimit.MonthlyBudgetService;
import com.gateway.llm_gateway.ratelimit.RateLimitFilter;
import com.gateway.llm_gateway.repository.ProviderRepository;
import com.gateway.llm_gateway.repository.TenantMonthlyUsageRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BugFixRegressionTest {

    @Test
    void streamTargetFailMidStreamProducesValidJsonForSpecialCharacters() throws Exception {
        AtomicReference<String> captured = new AtomicReference<>("");
        SseEmitter emitter = new SseEmitter() {
            @Override
            public void send(SseEventBuilder builder) {
                Set<ResponseBodyEmitter.DataWithMediaType> parts = builder.build();
                for (ResponseBodyEmitter.DataWithMediaType part : parts) {
                    captured.set(captured.get() + part.getData());
                }
            }
        };

        StreamTarget target = new StreamTarget(emitter);
        target.failMidStream("upstream \"error\" \\ line1\nline2\tboom");

        String raw = captured.get();
        int dataIdx = raw.indexOf("data:");
        assertThat(dataIdx).isGreaterThanOrEqualTo(0);
        String json = raw.substring(dataIdx + 5).trim();

        JsonNode parsed = new ObjectMapper().readTree(json);
        assertThat(parsed.path("error").path("type").asText()).isEqualTo("provider_error");
        assertThat(parsed.path("error").path("message").asText())
                .isEqualTo("upstream \"error\" \\ line1\nline2\tboom");
    }

    @Test
    void cachedBodyInputStreamSupportsBulkArrayRead() throws Exception {
        MockHttpServletRequest raw = new MockHttpServletRequest("POST", "/v1/chat/completions");
        String payload = "{\"model\":\"mock-only\",\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}";
        raw.setContent(payload.getBytes(StandardCharsets.UTF_8));

        CachedBodyHttpServletRequest wrapped = new CachedBodyHttpServletRequest(raw, 4096);
        byte[] buf = new byte[payload.length()];
        int read = wrapped.getInputStream().read(buf, 0, buf.length);

        assertThat(read).isEqualTo(payload.length());
        assertThat(new String(buf, StandardCharsets.UTF_8)).isEqualTo(payload);
    }

    @Test
    void modelAliasResolverCachesProviderMetadataAndEvictsImmediately() {
        GatewayProperties props = new GatewayProperties();
        props.getModels().put("default-small", List.of(new ModelTarget("openai", "gpt-4o-mini")));

        ProviderRepository repo = mock(ProviderRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                Provider.builder().id("openai").name("OpenAI").priority(1).enabled(true).build()
        ));

        ModelAliasResolver resolver = new ModelAliasResolver(props, repo);
        assertThat(resolver.resolveCandidates("default-small")).hasSize(1);
        assertThat(resolver.resolveCandidates("default-small")).hasSize(1);
        verify(repo, times(1)).findAll();

        resolver.evictProviderCache();
        assertThat(resolver.resolveCandidates("default-small")).hasSize(1);
        verify(repo, times(2)).findAll();
    }

    @Test
    void semanticCacheReusesSensitiveDataRedactorForExtendedSecretPatterns() {
        GatewayProperties props = new GatewayProperties();
        SemanticCacheService service = new SemanticCacheService(
                mock(JdbcTemplate.class),
                mock(EmbeddingClient.class),
                props,
                new ObjectMapper(),
                new SensitiveDataRedactor(),
                new SimpleMeterRegistry());
        Tenant tenant = Tenant.builder().id(UUID.randomUUID()).name("acme").build();

        List<String> sensitivePrompts = List.of(
                "Call me at +1 555-123-4567",
                "Auth header is Bearer eyJhbGciOiJIUzI1NiJ9.abcdef",
                "AWS key AKIA1234567890ABCDEF",
                "Admin token lgk_admin_supersecret123"
        );
        for (String prompt : sensitivePrompts) {
            ChatCompletionRequest req = ChatCompletionRequest.builder()
                    .model("default-small").temperature(0.0).stream(false)
                    .messages(List.of(ChatMessage.builder().role("user").content(prompt).build()))
                    .build();
            assertThat(service.lookup(tenant, req, null).status())
                    .as("Expected BYPASS for: %s", prompt)
                    .isEqualTo(CacheLookupResult.CacheStatus.BYPASS);
        }
    }

    @Test
    void anomalyDetectorPrunesStaleEventsEvenWhenDeliveredOutOfOrder() {
        GatewayProperties props = new GatewayProperties();
        props.getKafka().setWindowSeconds(30);
        props.getKafka().setMinSamples(2);
        props.getKafka().setErrorRateThreshold(0.5);
        props.getKafka().setAutoAnalyzeEnabled(false);

        AnomalyDetectionService service = new AnomalyDetectionService(
                props, null, null, null, new SimpleMeterRegistry());

        Instant tNow = Instant.now();
        UUID tenant = UUID.randomUUID();

        // Out-of-order: recent healthy event arrives before an expired 503 event
        service.processEvent(new UsageEvent(tenant, "openai", "default-small", 200, false, 0, 10, 10, 50, null, tNow));
        List<AnomalyAlert> alerts = service.processEvent(
                new UsageEvent(tenant, "openai", "default-small", 503, false, 0, 10, 0, 50, "SERVER_ERROR", tNow.minusSeconds(120)));

        // Expired 503 event must be pruned immediately, so no false ERROR_BURST alert fires
        assertThat(alerts).isEmpty();
        assertThat(service.getRecentAlerts()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void monthlyBudgetSkipsRedundantThirdRedisGetWhenSetIfAbsentSucceeds() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenReturn(null);
        when(valueOps.setIfAbsent(anyString(), anyString(), any())).thenReturn(Boolean.TRUE);

        TenantMonthlyUsageRepository repo = mock(TenantMonthlyUsageRepository.class);
        when(repo.findById(any())).thenReturn(Optional.empty());

        MonthlyBudgetService service = new MonthlyBudgetService(
                redis, repo, new GatewayProperties(), new SimpleMeterRegistry(), Clock.systemUTC());
        Tenant tenant = Tenant.builder().id(UUID.randomUUID()).name("acme").monthlyTokenBudget(1000L).build();

        assertThat(service.checkBudgetStatus(tenant)).isEqualTo(MonthlyBudgetService.BudgetStatus.OK);
        verify(valueOps, times(1)).get(anyString());
    }

    @Test
    void globalExceptionHandlerFormatsUniformErrorEnvelopeWithRequestId() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/chat/completions");
        req.setAttribute(RateLimitFilter.REQUEST_ID_ATTR, "req_test_123");

        var depthResp = handler.handleUnreadableBody(
                new HttpMessageNotReadableException("Document nesting depth (33) exceeds maximum",
                        (org.springframework.http.HttpInputMessage) null),
                req);
        assertThat(depthResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(depthResp.getBody()).containsKey("error");
        assertThat(depthResp.getBody().get("error").toString()).contains("nesting depth", "req_test_123");

        var unexpectedResp = handler.handleUnexpected(new RuntimeException("boom sensitive"), req);
        assertThat(unexpectedResp.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(unexpectedResp.getBody().get("error").toString())
                .doesNotContain("boom sensitive")
                .contains("req_test_123");
    }
}

