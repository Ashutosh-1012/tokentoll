package com.gateway.llm_gateway.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.dto.Choice;
import com.gateway.llm_gateway.entity.Tenant;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SemanticCacheServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private EmbeddingClient embeddingClient;

    private GatewayProperties properties;
    private ObjectMapper objectMapper;
    private SemanticCacheService service;
    private Tenant tenant;

    @BeforeEach
    void setUp() {
        properties = new GatewayProperties();
        properties.getCache().setEnabled(true);
        properties.getCache().setSimilarityThreshold(0.95);
        properties.getCache().setMaxTemperature(0.3);
        properties.getCache().setLookupTimeoutMs(150);
        properties.getCache().setPiiGuardEnabled(true);

        objectMapper = new ObjectMapper();
        service = new SemanticCacheService(
                jdbcTemplate, embeddingClient, properties, objectMapper, new SimpleMeterRegistry());

        tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .name("acme")
                .build();
    }

    @Test
    void bypassWhenCacheDisabled() {
        properties.getCache().setEnabled(false);
        CacheLookupResult result = service.lookup(tenant, simpleRequest("Hello world", 0.0), null);
        assertThat(result.status()).isEqualTo(CacheLookupResult.CacheStatus.BYPASS);
        verifyNoInteractions(jdbcTemplate, embeddingClient);
    }

    @Test
    void bypassWhenCacheControlNoCache() {
        CacheLookupResult result = service.lookup(tenant, simpleRequest("Hello world", 0.0), "no-cache");
        assertThat(result.status()).isEqualTo(CacheLookupResult.CacheStatus.BYPASS);
        verifyNoInteractions(jdbcTemplate, embeddingClient);
    }

    @Test
    void bypassWhenTemperatureExceedsLimit() {
        CacheLookupResult result = service.lookup(tenant, simpleRequest("Hello world", 0.7), null);
        assertThat(result.status()).isEqualTo(CacheLookupResult.CacheStatus.BYPASS);
        verifyNoInteractions(jdbcTemplate, embeddingClient);
    }

    @Test
    void bypassWhenToolsOrToolChoicePresent() {
        ChatCompletionRequest req = simpleRequest("Check weather", 0.0);
        req.setTools(List.of("weather_tool"));
        assertThat(service.lookup(tenant, req, null).status()).isEqualTo(CacheLookupResult.CacheStatus.BYPASS);

        ChatCompletionRequest req2 = simpleRequest("Check weather", 0.0);
        req2.setToolChoice("auto");
        assertThat(service.lookup(tenant, req2, null).status()).isEqualTo(CacheLookupResult.CacheStatus.BYPASS);
        verifyNoInteractions(jdbcTemplate, embeddingClient);
    }

    @Test
    void bypassWhenStreamingRequested() {
        ChatCompletionRequest req = simpleRequest("Hello", 0.0);
        req.setStream(true);
        assertThat(service.lookup(tenant, req, null).status()).isEqualTo(CacheLookupResult.CacheStatus.BYPASS);
        verifyNoInteractions(jdbcTemplate, embeddingClient);
    }

    @Test
    void bypassWhenPiiOrSecretDetected() {
        assertThat(service.lookup(tenant, simpleRequest("Send receipt to alice@example.com", 0.0), null).status())
                .isEqualTo(CacheLookupResult.CacheStatus.BYPASS);
        assertThat(service.lookup(tenant, simpleRequest("Use key sk-1234567890abcdef", 0.0), null).status())
                .isEqualTo(CacheLookupResult.CacheStatus.BYPASS);
        verifyNoInteractions(jdbcTemplate, embeddingClient);
    }

    @Test
    void exactMatchHitReturnsCachedResponseWithoutEmbedding() throws Exception {
        ChatCompletionResponse cached = sampleResponse("stop");
        String json = objectMapper.writeValueAsString(cached);
        UUID entryId = UUID.randomUUID();

        when(jdbcTemplate.query(
                contains("prompt_hash = ?"),
                any(RowMapper.class),
                eq(tenant.getId()),
                eq("gpt-4o-mini"),
                anyString()))
                .thenReturn(List.of(new SemanticCacheService.CachedRow(entryId, json)));

        CacheLookupResult result = service.lookup(tenant, simpleRequest("What is the capital of France?", 0.1), null);

        assertThat(result.status()).isEqualTo(CacheLookupResult.CacheStatus.HIT);
        assertThat(result.similarity()).isEqualTo(1.0);
        assertThat(result.response().getId()).isEqualTo(cached.getId());
        verifyNoInteractions(embeddingClient);
        verify(jdbcTemplate).update(contains("hit_count = hit_count + 1"), eq(entryId));
    }

    @Test
    void semanticMatchAboveThresholdReturnsHit() throws Exception {
        ChatCompletionResponse cached = sampleResponse("stop");
        String json = objectMapper.writeValueAsString(cached);
        UUID entryId = UUID.randomUUID();
        float[] vec = new float[]{1.0f, 0.0f};

        when(jdbcTemplate.query(contains("prompt_hash = ?"), any(RowMapper.class), any(), any(), any()))
                .thenReturn(List.of());
        when(embeddingClient.embed(anyString())).thenReturn(Optional.of(vec));
        when(jdbcTemplate.query(
                contains("prompt_embedding <=>"),
                any(RowMapper.class),
                anyString(),
                eq(tenant.getId()),
                eq("gpt-4o-mini"),
                anyString()))
                .thenReturn(List.of(new SemanticCacheService.SemanticRow(entryId, json, 0.965)));

        CacheLookupResult result = service.lookup(tenant, simpleRequest("France capital city?", 0.0), null);

        assertThat(result.status()).isEqualTo(CacheLookupResult.CacheStatus.HIT);
        assertThat(result.similarity()).isEqualTo(0.965);
        assertThat(result.response().getId()).isEqualTo(cached.getId());
    }

    @Test
    void semanticMatchBelowThresholdReturnsMiss() throws Exception {
        String json = objectMapper.writeValueAsString(sampleResponse("stop"));
        float[] vec = new float[]{1.0f, 0.0f};

        when(jdbcTemplate.query(contains("prompt_hash = ?"), any(RowMapper.class), any(), any(), any()))
                .thenReturn(List.of());
        when(embeddingClient.embed(anyString())).thenReturn(Optional.of(vec));
        when(jdbcTemplate.query(
                contains("prompt_embedding <=>"),
                any(RowMapper.class),
                anyString(),
                eq(tenant.getId()),
                eq("gpt-4o-mini"),
                anyString()))
                .thenReturn(List.of(new SemanticCacheService.SemanticRow(UUID.randomUUID(), json, 0.89)));

        CacheLookupResult result = service.lookup(tenant, simpleRequest("Capital of Germany?", 0.0), null);

        assertThat(result.status()).isEqualTo(CacheLookupResult.CacheStatus.MISS);
        assertThat(result.promptHash()).isNotBlank();
        assertThat(result.embedding()).isEqualTo(vec);
    }

    @Test
    void embeddingFailureFallsBackToMiss() {
        when(jdbcTemplate.query(contains("prompt_hash = ?"), any(RowMapper.class), any(), any(), any()))
                .thenReturn(List.of());
        when(embeddingClient.embed(anyString())).thenReturn(Optional.empty());

        CacheLookupResult result = service.lookup(tenant, simpleRequest("Hello", 0.0), null);

        assertThat(result.status()).isEqualTo(CacheLookupResult.CacheStatus.MISS);
        assertThat(result.embedding()).isNull();
    }

    @Test
    void lookupExceedingTimeoutBudgetFallsBackToMiss() throws Exception {
        properties.getCache().setLookupTimeoutMs(5);
        String json = objectMapper.writeValueAsString(sampleResponse("stop"));
        float[] vec = new float[]{1.0f, 0.0f};

        when(jdbcTemplate.query(contains("prompt_hash = ?"), any(RowMapper.class), any(), any(), any()))
                .thenReturn(List.of());
        when(embeddingClient.embed(anyString())).thenReturn(Optional.of(vec));
        when(jdbcTemplate.query(
                contains("prompt_embedding <=>"),
                any(RowMapper.class),
                anyString(),
                eq(tenant.getId()),
                eq("gpt-4o-mini"),
                anyString()))
                .thenAnswer(inv -> {
                    Thread.sleep(25);
                    return List.of(new SemanticCacheService.SemanticRow(UUID.randomUUID(), json, 0.99));
                });

        CacheLookupResult result = service.lookup(tenant, simpleRequest("Slow query", 0.0), null);

        assertThat(result.status()).isEqualTo(CacheLookupResult.CacheStatus.MISS);
    }

    @Test
    void putAsyncWritesOnlyWhenFinishReasonIsStop() {
        CacheLookupResult miss = CacheLookupResult.miss("abc123", new float[]{0.5f, 0.5f});
        ChatCompletionRequest req = simpleRequest("Hello", 0.0);

        service.putAsync(tenant, req, miss, sampleResponse("length"));
        verifyNoInteractions(jdbcTemplate);

        service.putAsync(tenant, req, miss, sampleResponse("stop"));
        verify(jdbcTemplate).update(
                contains("INSERT INTO semantic_cache"),
                eq(tenant.getId()),
                eq("gpt-4o-mini"),
                eq("abc123"),
                anyString(),
                anyString(),
                any());
    }

    @Test
    void purgeAndStatsDelegateToJdbcTemplate() {
        when(jdbcTemplate.update("DELETE FROM semantic_cache")).thenReturn(5);
        when(jdbcTemplate.update("DELETE FROM semantic_cache WHERE tenant_id = ?", tenant.getId())).thenReturn(2);
        when(jdbcTemplate.queryForObject(anyString(), any(RowMapper.class)))
                .thenReturn(new SemanticCacheService.CacheStats(3L, 12L));

        assertThat(service.purgeAll()).isEqualTo(5);
        assertThat(service.purgeByTenant(tenant.getId())).isEqualTo(2);
        SemanticCacheService.CacheStats stats = service.getStats();
        assertThat(stats.activeEntries()).isEqualTo(3L);
        assertThat(stats.totalHits()).isEqualTo(12L);
    }

    private ChatCompletionRequest simpleRequest(String prompt, double temperature) {
        return ChatCompletionRequest.builder()
                .model("gpt-4o-mini")
                .temperature(temperature)
                .stream(false)
                .messages(List.of(ChatMessage.builder().role("user").content(prompt).build()))
                .build();
    }

    private ChatCompletionResponse sampleResponse(String finishReason) {
        return ChatCompletionResponse.builder()
                .id("chatcmpl-test-1")
                .model("gpt-4o-mini")
                .choices(List.of(Choice.builder()
                        .index(0)
                        .message(ChatMessage.builder().role("assistant").content("Paris").build())
                        .finishReason(finishReason)
                        .build()))
                .build();
    }
}
