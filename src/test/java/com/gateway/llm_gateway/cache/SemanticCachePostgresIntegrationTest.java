package com.gateway.llm_gateway.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.dto.Choice;
import com.gateway.llm_gateway.entity.Tenant;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.List;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class SemanticCachePostgresIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("llmgateway_test")
            .withUsername("gateway")
            .withPassword("gateway");

    private static JdbcTemplate jdbcTemplate;
    private static SemanticCacheService cacheService;
    private static Tenant tenantA;
    private static Tenant tenantB;

    @BeforeAll
    static void initDatabase() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        DriverManagerDataSource ds = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());

        Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        jdbcTemplate = new JdbcTemplate(ds);

        UUID tenantAId = UUID.randomUUID();
        UUID tenantBId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO tenants (id, name, plan) VALUES (?, ?, 'pro')", tenantAId, "tenant-a");
        jdbcTemplate.update("INSERT INTO tenants (id, name, plan) VALUES (?, ?, 'free')", tenantBId, "tenant-b");

        tenantA = Tenant.builder().id(tenantAId).name("tenant-a").build();
        tenantB = Tenant.builder().id(tenantBId).name("tenant-b").build();

        GatewayProperties props = new GatewayProperties();
        props.getCache().setEnabled(true);
        props.getCache().setEmbeddingProvider("local");
        props.getCache().setSimilarityThreshold(0.95);
        props.getCache().setTtlSeconds(3600);
        // Unpooled DriverManagerDataSource opens a fresh TCP connection per query in Testcontainers
        props.getCache().setLookupTimeoutMs(2000);

        EmbeddingClient embeddingClient = new EmbeddingClient(props);
        cacheService = new SemanticCacheService(
                jdbcTemplate, embeddingClient, props, new ObjectMapper(), new SimpleMeterRegistry());
    }

    @BeforeEach
    void cleanCache() {
        cacheService.purgeAll();
    }

    @Test
    void exactAndSemanticHitPlusTenantIsolationAndTtlAndPurge() {
        ChatCompletionRequest req1 = request("What is the capital of France?");
        CacheLookupResult miss = cacheService.lookup(tenantA, req1, null);
        assertThat(miss.status()).isEqualTo(CacheLookupResult.CacheStatus.MISS);

        cacheService.putAsync(tenantA, req1, miss, response("Paris is the capital of France."));

        // 1. Exact SHA-256 hit for Tenant A
        CacheLookupResult exactHit = cacheService.lookup(tenantA, req1, null);
        assertThat(exactHit.status()).isEqualTo(CacheLookupResult.CacheStatus.HIT);
        assertThat(exactHit.similarity()).isEqualTo(1.0);
        assertThat(exactHit.response().getChoices().get(0).getMessage().getContent())
                .isEqualTo("Paris is the capital of France.");

        // 2. Semantic paraphrase hit via pgvector HNSW (<=>) for Tenant A
        ChatCompletionRequest paraphrase = request("what is the capital of france");
        CacheLookupResult semanticHit = cacheService.lookup(tenantA, paraphrase, null);
        assertThat(semanticHit.status()).isEqualTo(CacheLookupResult.CacheStatus.HIT);
        assertThat(semanticHit.similarity()).isGreaterThanOrEqualTo(0.95);

        // 3. Look-alike negative must MISS for Tenant A
        CacheLookupResult negative = cacheService.lookup(tenantA, request("What is the capital of Germany?"), null);
        assertThat(negative.status()).isEqualTo(CacheLookupResult.CacheStatus.MISS);

        // 4. Tenant B isolation: must MISS even for the exact same prompt
        CacheLookupResult tenantBMiss = cacheService.lookup(tenantB, req1, null);
        assertThat(tenantBMiss.status()).isEqualTo(CacheLookupResult.CacheStatus.MISS);

        // 5. Cache-Control: no-cache bypass
        CacheLookupResult bypass = cacheService.lookup(tenantA, req1, "no-cache");
        assertThat(bypass.status()).isEqualTo(CacheLookupResult.CacheStatus.BYPASS);

        // 6. Stats reflect 1 active entry and >= 2 hits
        SemanticCacheService.CacheStats stats = cacheService.getStats();
        assertThat(stats.activeEntries()).isEqualTo(1L);
        assertThat(stats.totalHits()).isGreaterThanOrEqualTo(2L);

        // 7. TTL expiration causes MISS
        jdbcTemplate.update("UPDATE semantic_cache SET expires_at = NOW() - INTERVAL '1 minute'");
        CacheLookupResult expiredMiss = cacheService.lookup(tenantA, req1, null);
        assertThat(expiredMiss.status()).isEqualTo(CacheLookupResult.CacheStatus.MISS);

        // 8. Purge by tenant removes entries
        jdbcTemplate.update("UPDATE semantic_cache SET expires_at = NOW() + INTERVAL '1 hour'");
        assertThat(cacheService.purgeByTenant(tenantA.getId())).isEqualTo(1);
        assertThat(cacheService.getStats().activeEntries()).isZero();
    }

    private static ChatCompletionRequest request(String content) {
        return ChatCompletionRequest.builder()
                .model("gpt-4o-mini")
                .temperature(0.0)
                .stream(false)
                .messages(List.of(ChatMessage.builder().role("user").content(content).build()))
                .build();
    }

    private static ChatCompletionResponse response(String answer) {
        return ChatCompletionResponse.builder()
                .id("chatcmpl-pg-1")
                .model("gpt-4o-mini")
                .choices(List.of(Choice.builder()
                        .index(0)
                        .message(ChatMessage.builder().role("assistant").content(answer).build())
                        .finishReason("stop")
                        .build()))
                .build();
    }
}
