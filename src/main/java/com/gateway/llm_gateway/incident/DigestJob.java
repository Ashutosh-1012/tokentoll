package com.gateway.llm_gateway.incident;

import com.gateway.llm_gateway.cache.EmbeddingClient;
import com.gateway.llm_gateway.config.GatewayProperties;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Periodically aggregates request_logs over a rolling window, summarizes telemetry
 * without raw prompts/responses, redacts sensitive tokens, embeds the digest,
 * and stores it in incident_docs (source = 'log_digest').
 */
@Service
@Slf4j
public class DigestJob {

    private final JdbcTemplate jdbcTemplate;
    private final EmbeddingClient embeddingClient;
    private final SensitiveDataRedactor redactor;
    private final GatewayProperties gatewayProperties;
    private final MeterRegistry meterRegistry;

    @Autowired
    public DigestJob(JdbcTemplate jdbcTemplate,
                     EmbeddingClient embeddingClient,
                     SensitiveDataRedactor redactor,
                     GatewayProperties gatewayProperties,
                     ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(jdbcTemplate, embeddingClient, redactor, gatewayProperties,
                meterRegistryProvider.getIfAvailable());
    }

    public DigestJob(JdbcTemplate jdbcTemplate,
                     EmbeddingClient embeddingClient,
                     SensitiveDataRedactor redactor,
                     GatewayProperties gatewayProperties,
                     MeterRegistry meterRegistry) {
        this.jdbcTemplate = jdbcTemplate;
        this.embeddingClient = embeddingClient;
        this.redactor = redactor;
        this.gatewayProperties = gatewayProperties;
        this.meterRegistry = meterRegistry;
    }

    @Scheduled(fixedDelayString = "${gateway.incidents.digest-interval-ms:300000}", initialDelay = 60_000)
    public void runScheduledDigest() {
        if (!gatewayProperties.getIncidents().isEnabled()) {
            return;
        }
        try {
            int windowMinutes = Math.max(1, gatewayProperties.getIncidents().getDigestWindowMinutes());
            Instant to = Instant.now();
            Instant from = to.minus(windowMinutes, ChronoUnit.MINUTES);
            generateDigest(from, to);
        } catch (Exception e) {
            log.warn("Scheduled incident digest job failed (existing digests retained): {}", e.getMessage());
            if (meterRegistry != null) {
                meterRegistry.counter("gateway.incident.digest.errors").increment();
            }
        }
    }

    public Optional<String> generateDigest(Instant from, Instant to) {
        Timestamp fromTs = Timestamp.from(from);
        Timestamp toTs = Timestamp.from(to);

        List<RowAgg> rows = jdbcTemplate.query("""
                SELECT provider,
                       COALESCE(error_type, 'NONE') AS error_type,
                       COUNT(*) AS total,
                       COUNT(*) FILTER (WHERE status >= 500) AS err_5xx,
                       COUNT(*) FILTER (WHERE status = 429) AS err_429,
                       COUNT(*) FILTER (WHERE cache_hit = TRUE) AS cache_hits,
                       COALESCE(SUM(failover_count), 0) AS failovers,
                       COALESCE(PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY latency_ms), 0)::INT AS p95_ms
                FROM request_logs
                WHERE created_at >= ? AND created_at <= ?
                GROUP BY provider, COALESCE(error_type, 'NONE')
                ORDER BY total DESC
                LIMIT 20
                """,
                (rs, rowNum) -> new RowAgg(
                        rs.getString("provider"),
                        rs.getString("error_type"),
                        rs.getLong("total"),
                        rs.getLong("err_5xx"),
                        rs.getLong("err_429"),
                        rs.getLong("cache_hits"),
                        rs.getLong("failovers"),
                        rs.getInt("p95_ms")
                ),
                fromTs, toTs
        );

        if (rows.isEmpty()) {
            return Optional.empty();
        }

        long total = rows.stream().mapToLong(RowAgg::total).sum();
        long err5xx = rows.stream().mapToLong(RowAgg::err5xx).sum();
        long err429 = rows.stream().mapToLong(RowAgg::err429).sum();
        long cacheHits = rows.stream().mapToLong(RowAgg::cacheHits).sum();
        long failovers = rows.stream().mapToLong(RowAgg::failovers).sum();
        int maxP95 = rows.stream().mapToInt(RowAgg::p95Ms).max().orElse(0);

        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT,
                "Log digest %s to %s: total=%d, 5xx=%d (%.1f%%), 429=%d (%.1f%%), cacheHits=%d (%.1f%%), failovers=%d, p95LatencyMs=%d.%n",
                from, to, total,
                err5xx, total > 0 ? (err5xx * 100.0 / total) : 0.0,
                err429, total > 0 ? (err429 * 100.0 / total) : 0.0,
                cacheHits, total > 0 ? (cacheHits * 100.0 / total) : 0.0,
                failovers, maxP95));
        sb.append("Breakdown by provider/error_type:\n");
        for (RowAgg r : rows) {
            sb.append(String.format(Locale.ROOT,
                    "- provider=%s error_type=%s requests=%d 5xx=%d 429=%d cacheHits=%d failovers=%d p95Ms=%d%n",
                    r.provider(), r.errorType(), r.total(), r.err5xx(),
                    r.err429(), r.cacheHits(), r.failovers(), r.p95Ms()));
        }

        String redacted = redactor.redact(sb.toString().trim());
        String referenceId = "digest:" + from.truncatedTo(ChronoUnit.SECONDS) + "_" + to.truncatedTo(ChronoUnit.SECONDS);
        String title = "Log Digest (" + total + " reqs, 5xx=" + err5xx + ", 429=" + err429 + ", p95=" + maxP95 + "ms)";

        float[] embedding = embeddingClient.embed(redacted)
                .orElseGet(() -> embeddingClient.embedLocal(redacted));
        String vectorLiteral = EmbeddingClient.toPgVectorLiteral(embedding);

        jdbcTemplate.update("""
                INSERT INTO incident_docs (source, reference_id, title, content, metadata, embedding, window_start, window_end)
                VALUES ('log_digest', ?, ?, ?, CAST(? AS jsonb), CAST(? AS vector), ?, ?)
                ON CONFLICT (source, reference_id)
                DO UPDATE SET title = EXCLUDED.title,
                              content = EXCLUDED.content,
                              metadata = EXCLUDED.metadata,
                              embedding = EXCLUDED.embedding,
                              window_start = EXCLUDED.window_start,
                              window_end = EXCLUDED.window_end
                """,
                referenceId,
                title,
                redacted,
                String.format(Locale.ROOT, "{\"total\":%d,\"err5xx\":%d,\"err429\":%d,\"p95Ms\":%d}",
                        total, err5xx, err429, maxP95),
                vectorLiteral,
                fromTs,
                toTs
        );

        return Optional.of(referenceId);
    }

    private record RowAgg(String provider, String errorType, long total, long err5xx,
                          long err429, long cacheHits, long failovers, int p95Ms) {}
}
