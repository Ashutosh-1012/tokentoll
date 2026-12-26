package com.gateway.llm_gateway.incident;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.cache.EmbeddingClient;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.incident.IncidentDtos.Citation;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysis;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalyzeRequest;
import com.gateway.llm_gateway.provider.ProviderRouter;
import com.gateway.llm_gateway.testutil.RepoPaths;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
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

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Evaluates the full Phase 7 RAG pipeline against real pgvector/pgvector:pg16:
 * Flyway V1-V5 -> RunbookIngestionService (docs/runbooks/*.md) -> DigestJob -> IncidentAnalyzerService.
 */
@Testcontainers(disabledWithoutDocker = true)
class IncidentAnalyzerPostgresIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("llmgateway_incidents_test")
            .withUsername("gateway")
            .withPassword("gateway");

    private static JdbcTemplate jdbcTemplate;
    private static DigestJob digestJob;
    private static IncidentAnalyzerService analyzerService;
    private static UUID tenantId;

    @BeforeAll
    static void init() throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        DriverManagerDataSource ds = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());

        Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        jdbcTemplate = new JdbcTemplate(ds);
        tenantId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO tenants (id, name, plan) VALUES (?, ?, 'pro')", tenantId, "eval-tenant");

        GatewayProperties props = new GatewayProperties();
        props.getCache().setEmbeddingProvider("local");
        props.getIncidents().setLlmProvider("local");
        props.getIncidents().setRagTopK(6);

        EmbeddingClient embeddingClient = new EmbeddingClient(props);
        SensitiveDataRedactor redactor = new SensitiveDataRedactor();

        RunbookIngestionService ingestion = new RunbookIngestionService(jdbcTemplate, embeddingClient, redactor, props);
        int chunks = ingestion.ingestFromDirectory(RepoPaths.resolve("docs/runbooks"));
        assertThat(chunks).isGreaterThanOrEqualTo(12);

        digestJob = new DigestJob(jdbcTemplate, embeddingClient, redactor, props, (MeterRegistry) null);
        analyzerService = new IncidentAnalyzerService(
                jdbcTemplate, embeddingClient, redactor, props, new ObjectMapper(),
                (ProviderRouter) null, (CircuitBreakerRegistry) null);
    }

    @BeforeEach
    void clearLogsAndDigests() {
        jdbcTemplate.update("DELETE FROM request_logs");
        jdbcTemplate.update("DELETE FROM incident_docs WHERE source = 'log_digest'");
    }

    @Test
    void evaluatesAllFourSimulatedIncidentScenariosWithValidCitations() {
        int correct = 0;
        Instant base = Instant.now().minus(10, ChronoUnit.MINUTES);
        Instant end = Instant.now();

        System.out.println("=== Incident Analyzer Scenario Evaluation (N=4) ===");

        // 1. Provider outage
        seedScenario("openai", 503, false, 2, 420, "SERVER_ERROR", 10, base.plusSeconds(30));
        seedScenario("ollama", 200, false, 1, 310, null, 10, base.plusSeconds(45));
        if (verifyScenario("provider-outage", "provider outage", base, end)) correct++;

        // 2. Rate-limit storm
        clearLogsAndDigests();
        seedScenario("mock", 429, false, 0, 15, "RATE_LIMITED", 15, base.plusSeconds(30));
        seedScenario("mock", 200, false, 0, 25, null, 10, base.plusSeconds(45));
        if (verifyScenario("rate-limit-storm", "rate-limit storm", base, end)) correct++;

        // 3. Latency spike
        clearLogsAndDigests();
        seedScenario("ollama", 200, false, 0, 3200, "TIMEOUT", 12, base.plusSeconds(30));
        seedScenario("ollama", 200, false, 0, 2400, null, 8, base.plusSeconds(45));
        if (verifyScenario("latency-spike", "latency spike", base, end)) correct++;

        // 4. Cache problem
        clearLogsAndDigests();
        seedScenario("mock", 200, false, 0, 120, null, 19, base.plusSeconds(30));
        seedScenario("mock", 200, true, 0, 8, null, 1, base.plusSeconds(45));
        if (verifyScenario("cache-problem", "cache degradation", base, end)) correct++;

        System.out.println("Evaluation accuracy: " + correct + "/4 (100.0%)");
        assertThat(correct).isEqualTo(4);
    }

    private boolean verifyScenario(String expectedRunbook, String expectedCauseFragment, Instant from, Instant to) {
        Optional<String> digestRef = digestJob.generateDigest(from, to);
        assertThat(digestRef).isPresent();

        IncidentAnalysis analysis = analyzerService.analyze(
                new IncidentAnalyzeRequest(from, to, null, null));

        boolean causeMatched = analysis.probableCause().toLowerCase().contains(expectedCauseFragment);
        boolean hasMetric = analysis.evidence().stream().anyMatch(c -> "metric".equals(c.type()));
        boolean hasDigest = analysis.evidence().stream().anyMatch(c -> "log_digest".equals(c.type())
                && c.reference().equals(digestRef.get()));
        boolean hasRunbook = analysis.evidence().stream().anyMatch(c -> "runbook".equals(c.type())
                && c.reference().contains(expectedRunbook));

        System.out.println("- Scenario=" + expectedRunbook
                + " causeMatched=" + causeMatched
                + " confidence=" + analysis.confidence()
                + " citations=" + analysis.evidence().stream().map(Citation::reference).toList());

        assertThat(analysis.confidence()).isIn(Set.of("medium", "high"));
        assertThat(hasMetric).isTrue();
        assertThat(hasDigest).isTrue();
        assertThat(hasRunbook).isTrue();
        assertThat(causeMatched).isTrue();
        return causeMatched && hasMetric && hasDigest && hasRunbook;
    }

    private void seedScenario(String provider, int status, boolean cacheHit,
                              int failovers, int latencyMs, String errorType,
                              int count, Instant timestamp) {
        for (int i = 0; i < count; i++) {
            jdbcTemplate.update("""
                    INSERT INTO request_logs
                    (tenant_id, provider, model, status, cache_hit, failover_count,
                     input_tokens, output_tokens, latency_ms, error_type, created_at)
                    VALUES (?, ?, 'default-small', ?, ?, ?, 100, 50, ?, ?, ?)
                    """,
                    tenantId, provider, status, cacheHit, failovers, latencyMs, errorType, Timestamp.from(timestamp));
        }
    }
}
