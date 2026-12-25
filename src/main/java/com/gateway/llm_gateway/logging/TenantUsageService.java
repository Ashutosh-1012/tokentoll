package com.gateway.llm_gateway.logging;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Queries aggregated per-tenant usage, latency percentiles, cache hit ratio,
 * failovers, and estimated USD cost for GET /admin/tenants/{tenantId}/usage.
 */
@Service
@RequiredArgsConstructor
public class TenantUsageService {

    private final JdbcTemplate jdbcTemplate;

    public UsageReport getUsageReport(UUID tenantId, Instant from, Instant to, String groupBy) {
        return buildReport(tenantId, from, to, groupBy);
    }

    public UsageReport getGlobalUsageReport(Instant from, Instant to, String groupBy) {
        return buildReport(null, from, to, groupBy);
    }

    private UsageReport buildReport(UUID tenantId, Instant from, Instant to, String groupBy) {
        if (from == null || to == null || !from.isBefore(to)) {
            throw new IllegalArgumentException("'from' must be strictly before 'to'");
        }
        String truncUnit = "hour".equalsIgnoreCase(groupBy) ? "hour" : "day";
        Timestamp fromTs = Timestamp.from(from);
        Timestamp toTs = Timestamp.from(to);

        String tenantFilter = tenantId != null ? "r.tenant_id = ? AND " : "";
        Object[] args = tenantId != null
                ? new Object[]{tenantId, fromTs, toTs}
                : new Object[]{fromTs, toTs};

        UsageTotals totals = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) AS requests,
                       COALESCE(SUM(r.input_tokens), 0) AS input_tokens,
                       COALESCE(SUM(r.output_tokens), 0) AS output_tokens,
                       COUNT(*) FILTER (WHERE r.cache_hit = TRUE) AS cache_hits,
                       COALESCE(SUM(r.failover_count), 0) AS failovers,
                       COALESCE(SUM(
                           CASE WHEN r.cache_hit = TRUE THEN 0
                                ELSE (r.input_tokens / 1000.0) * COALESCE(p.cost_per_1k_input, 0)
                                   + (r.output_tokens / 1000.0) * COALESCE(p.cost_per_1k_output, 0)
                           END
                       ), 0) AS estimated_cost_usd
                FROM request_logs r
                LEFT JOIN providers p ON p.id = r.provider
                WHERE %sr.created_at >= ?
                  AND r.created_at <= ?
                """.formatted(tenantFilter),
                (rs, rowNum) -> {
                    long requests = rs.getLong("requests");
                    long inputTokens = rs.getLong("input_tokens");
                    long outputTokens = rs.getLong("output_tokens");
                    long cacheHits = rs.getLong("cache_hits");
                    long failovers = rs.getLong("failovers");
                    double cost = BigDecimal.valueOf(rs.getDouble("estimated_cost_usd"))
                            .setScale(6, RoundingMode.HALF_UP)
                            .doubleValue();
                    double ratio = requests == 0 ? 0.0
                            : BigDecimal.valueOf((double) cacheHits / requests)
                                .setScale(4, RoundingMode.HALF_UP)
                                .doubleValue();
                    return new UsageTotals(requests, inputTokens, outputTokens, ratio, failovers, cost);
                },
                args
        );

        String bucketTenantFilter = tenantId != null ? "tenant_id = ? AND " : "";
        String bucketSql = """
                SELECT date_trunc('%s', created_at) AS bucket_start,
                       COUNT(*) AS requests,
                       COALESCE(SUM(input_tokens + output_tokens), 0) AS tokens,
                       COALESCE(PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY latency_ms), 0)::INT AS p95_ms
                FROM request_logs
                WHERE %screated_at >= ?
                  AND created_at <= ?
                GROUP BY bucket_start
                ORDER BY bucket_start ASC
                """.formatted(truncUnit, bucketTenantFilter);

        List<UsageBucket> buckets = jdbcTemplate.query(
                bucketSql,
                (rs, rowNum) -> new UsageBucket(
                        rs.getTimestamp("bucket_start").toInstant(),
                        rs.getLong("requests"),
                        rs.getLong("tokens"),
                        rs.getInt("p95_ms")
                ),
                args
        );

        return new UsageReport(
                tenantId,
                from,
                to,
                totals != null ? totals : new UsageTotals(0, 0, 0, 0.0, 0, 0.0),
                buckets
        );
    }

    public record UsageTotals(
            long requests,
            long inputTokens,
            long outputTokens,
            double cacheHitRatio,
            long failovers,
            double estimatedCostUsd
    ) {}

    public record UsageBucket(
            Instant start,
            long requests,
            long tokens,
            int p95LatencyMs
    ) {}

    public record UsageReport(
            UUID tenantId,
            Instant from,
            Instant to,
            UsageTotals totals,
            List<UsageBucket> buckets
    ) {}
}
