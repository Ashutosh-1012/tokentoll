package com.gateway.llm_gateway.e2e;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.cache.CacheLookupResult;
import com.gateway.llm_gateway.cache.EmbeddingClient;
import com.gateway.llm_gateway.cache.SemanticCacheService;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.dto.Choice;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.incident.DigestJob;
import com.gateway.llm_gateway.incident.IncidentAnalyzerService;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysis;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalyzeRequest;
import com.gateway.llm_gateway.incident.RunbookIngestionService;
import com.gateway.llm_gateway.incident.SensitiveDataRedactor;
import com.gateway.llm_gateway.provider.ProviderRouter;
import com.gateway.llm_gateway.ratelimit.LocalRateLimiterFallback;
import com.gateway.llm_gateway.ratelimit.MonthlyBudgetService;
import com.gateway.llm_gateway.ratelimit.RateLimitDecision;
import com.gateway.llm_gateway.ratelimit.RateLimiterService;
import com.gateway.llm_gateway.repository.TenantMonthlyUsageRepository;
import com.gateway.llm_gateway.testutil.RepoPaths;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Full-stack E2E integration test running real pgvector/pgvector:pg16 + Redis 7 containers
 * verifying rate limiting, cache isolation, digest generation, RAG incident analysis, and purge.
 */
@Testcontainers(disabledWithoutDocker = true)
class GatewayFullStackE2ETest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("llmgateway_e2e")
            .withUsername("gateway")
            .withPassword("gateway");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    private static LettuceConnectionFactory redisFactory;
    private static JdbcTemplate jdbcTemplate;
    private static RateLimiterService rateLimiterService;
    private static SemanticCacheService cacheService;
    private static DigestJob digestJob;
    private static IncidentAnalyzerService analyzerService;
    private static Tenant tenantA;
    private static Tenant tenantB;

    @BeforeAll
    static void setUp() throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));

        DriverManagerDataSource ds = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        jdbcTemplate = new JdbcTemplate(ds);

        redisFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getFirstMappedPort());
        redisFactory.afterPropertiesSet();
        StringRedisTemplate redisTemplate = new StringRedisTemplate(redisFactory);

        GatewayProperties props = new GatewayProperties();
        props.getCache().setEmbeddingProvider("local");
        props.getCache().setLookupTimeoutMs(2000);
        props.getIncidents().setLlmProvider("local");
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();

        TenantMonthlyUsageRepository monthlyRepo = mock(TenantMonthlyUsageRepository.class);
        MonthlyBudgetService budgetService = new MonthlyBudgetService(
                redisTemplate, monthlyRepo, props, metrics, Clock.systemUTC());
        rateLimiterService = new RateLimiterService(
                redisTemplate, budgetService, new LocalRateLimiterFallback(props), props, metrics);

        EmbeddingClient embeddingClient = new EmbeddingClient(props);
        cacheService = new SemanticCacheService(jdbcTemplate, embeddingClient, props, new ObjectMapper(), metrics);

        SensitiveDataRedactor redactor = new SensitiveDataRedactor();
        RunbookIngestionService runbooks = new RunbookIngestionService(jdbcTemplate, embeddingClient, redactor, props);
        runbooks.ingestFromDirectory(RepoPaths.resolve("docs/runbooks"));

        digestJob = new DigestJob(jdbcTemplate, embeddingClient, redactor, props, metrics);
        analyzerService = new IncidentAnalyzerService(
                jdbcTemplate, embeddingClient, redactor, props, new ObjectMapper(),
                (ProviderRouter) null, (CircuitBreakerRegistry) null);

        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO tenants (id, name, plan, rpm_limit, tpm_limit) VALUES (?, 'e2e-a', 'pro', 60, 40000)", idA);
        jdbcTemplate.update("INSERT INTO tenants (id, name, plan, rpm_limit, tpm_limit) VALUES (?, 'e2e-b', 'free', 60, 40000)", idB);
        tenantA = Tenant.builder().id(idA).name("e2e-a").rpmLimit(60).tpmLimit(40000).monthlyTokenBudget(1_000_000L).build();
        tenantB = Tenant.builder().id(idB).name("e2e-b").rpmLimit(60).tpmLimit(40000).monthlyTokenBudget(1_000_000L).build();
    }

    @AfterAll
    static void tearDown() {
        if (redisFactory != null) {
            redisFactory.destroy();
        }
    }

    @Test
    void fullStackFlowRateLimitCacheIsolationAndIncidentAnalysis() {
        // 1. Redis Lua rate-limit reservation & refund on cache hit
        RateLimitDecision d1 = rateLimiterService.checkAndReserve(tenantA, 200);
        assertThat(d1.allowed()).isTrue();

        ChatCompletionRequest req = ChatCompletionRequest.builder()
                .model("default-small")
                .temperature(0.0)
                .stream(false)
                .messages(List.of(ChatMessage.builder().role("user").content("Explain circuit breakers").build()))
                .build();

        // 2. Semantic cache MISS -> write -> HIT for Tenant A; MISS for Tenant B
        CacheLookupResult miss = cacheService.lookup(tenantA, req, null);
        assertThat(miss.status()).isEqualTo(CacheLookupResult.CacheStatus.MISS);
        cacheService.putAsync(tenantA, req, miss, ChatCompletionResponse.builder()
                .id("chatcmpl-e2e-1")
                .model("default-small")
                .choices(List.of(Choice.builder()
                        .index(0)
                        .message(ChatMessage.builder().role("assistant").content("Circuit breakers fail fast.").build())
                        .finishReason("stop")
                        .build()))
                .build());
        rateLimiterService.reconcile(tenantA, d1.reservation(), 50, false);

        RateLimitDecision d2 = rateLimiterService.checkAndReserve(tenantA, 200);
        assertThat(d2.allowed()).isTrue();
        CacheLookupResult hit = cacheService.lookup(tenantA, req, null);
        assertThat(hit.status()).isEqualTo(CacheLookupResult.CacheStatus.HIT);
        rateLimiterService.refundAll(tenantA, d2.reservation());

        CacheLookupResult tenantBIsolated = cacheService.lookup(tenantB, req, null);
        assertThat(tenantBIsolated.status()).isEqualTo(CacheLookupResult.CacheStatus.MISS);

        // 3. Seed outage logs -> DigestJob -> IncidentAnalyzerService RAG with citations
        Instant from = Instant.now().minus(5, ChronoUnit.MINUTES);
        Instant to = Instant.now().plus(1, ChronoUnit.MINUTES);
        for (int i = 0; i < 8; i++) {
            jdbcTemplate.update("""
                    INSERT INTO request_logs
                    (tenant_id, provider, model, status, cache_hit, failover_count,
                     input_tokens, output_tokens, latency_ms, error_type, created_at)
                    VALUES (?, 'openai', 'default-small', 503, FALSE, 1, 50, 0, 350, 'SERVER_ERROR', ?)
                    """, tenantA.getId(), Timestamp.from(Instant.now()));
        }
        assertThat(digestJob.generateDigest(from, to)).isPresent();

        IncidentAnalysis analysis = analyzerService.analyze(new IncidentAnalyzeRequest(from, to, null, null));
        assertThat(analysis.probableCause()).containsIgnoringCase("provider outage");
        assertThat(analysis.evidence()).anyMatch(c -> "log_digest".equals(c.type()));
        assertThat(analysis.evidence()).anyMatch(c -> "runbook".equals(c.type()) && c.reference().contains("provider-outage"));

        // 4. Tenant-scoped cache purge removes Tenant A's cache entry
        assertThat(cacheService.purgeByTenant(tenantA.getId())).isEqualTo(1);
        assertThat(cacheService.getStats().activeEntries()).isZero();
    }
}
