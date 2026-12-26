package com.gateway.llm_gateway.security;

import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.auth.ApiKeyAuthenticationFilter;
import com.gateway.llm_gateway.auth.ApiKeyService;
import com.gateway.llm_gateway.auth.FailedAuthRateLimiter;
import com.gateway.llm_gateway.cache.CacheLookupResult;
import com.gateway.llm_gateway.cache.EmbeddingClient;
import com.gateway.llm_gateway.cache.SemanticCacheService;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.config.SecurityHardeningConfig;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.observability.GatewayTracing;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TenantIsolationAndSecurityTest {

    @Test
    void failedAuthAttemptsFromSameIpAreThrottledWith429() throws Exception {
        ApiKeyService apiKeyService = mock(ApiKeyService.class);
        when(apiKeyService.authenticate(anyString())).thenReturn(Optional.empty());
        FailedAuthRateLimiter limiter = new FailedAuthRateLimiter(3);
        ApiKeyAuthenticationFilter filter = new ApiKeyAuthenticationFilter(apiKeyService, GatewayTracing.noop(), limiter);

        for (int i = 0; i < 3; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/chat/completions");
            req.setRemoteAddr("203.0.113.10");
            req.addHeader("Authorization", "Bearer lgk_live_bad_" + i);
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertThat(res.getStatus()).isEqualTo(401);
        }

        // 4th attempt from same IP gets 429 Retry-After: 60
        MockHttpServletRequest blocked = new MockHttpServletRequest("POST", "/v1/chat/completions");
        blocked.setRemoteAddr("203.0.113.10");
        blocked.addHeader("Authorization", "Bearer lgk_live_bad_4");
        MockHttpServletResponse blockedRes = new MockHttpServletResponse();
        filter.doFilter(blocked, blockedRes, new MockFilterChain());
        assertThat(blockedRes.getStatus()).isEqualTo(429);
        assertThat(blockedRes.getHeader("Retry-After")).isEqualTo("60");

        // Different IP is unaffected
        MockHttpServletRequest otherIp = new MockHttpServletRequest("POST", "/v1/chat/completions");
        otherIp.setRemoteAddr("198.51.100.22");
        otherIp.addHeader("Authorization", "Bearer lgk_live_bad_other");
        MockHttpServletResponse otherRes = new MockHttpServletResponse();
        filter.doFilter(otherIp, otherRes, new MockFilterChain());
        assertThat(otherRes.getStatus()).isEqualTo(401);
    }

    @Test
    void jsonNestingDepthLimitRejectsDeeplyNestedPayload() {
        GatewayProperties props = new GatewayProperties();
        props.getSecurity().setMaxJsonNestingDepth(16);

        Jackson2ObjectMapperBuilder builder = new Jackson2ObjectMapperBuilder();
        new SecurityHardeningConfig().jsonNestingDepthCustomizer(props).customize(builder);
        ObjectMapper mapper = builder.build();

        String deeplyNested = "[".repeat(40) + "1" + "]".repeat(40);
        assertThatThrownBy(() -> mapper.readTree(deeplyNested))
                .isInstanceOf(StreamConstraintsException.class)
                .hasMessageContaining("nesting depth");
    }

    @Test
    void perTenantCacheDisableSwitchBypassesSemanticCache() {
        GatewayProperties props = new GatewayProperties();
        props.getCache().setDisabledTenants(List.of("hipaa-tenant"));

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        EmbeddingClient embed = mock(EmbeddingClient.class);
        SemanticCacheService service = new SemanticCacheService(
                jdbc, embed, props, new ObjectMapper(), new SimpleMeterRegistry());

        Tenant sensitive = Tenant.builder().id(UUID.randomUUID()).name("hipaa-tenant").build();
        ChatCompletionRequest req = ChatCompletionRequest.builder()
                .model("default-small")
                .temperature(0.0)
                .stream(false)
                .messages(List.of(ChatMessage.builder().role("user").content("hello").build()))
                .build();

        CacheLookupResult result = service.lookup(sensitive, req, null);
        assertThat(result.status()).isEqualTo(CacheLookupResult.CacheStatus.BYPASS);
        verifyNoInteractions(jdbc, embed);
    }
}
