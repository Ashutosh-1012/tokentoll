package com.gateway.llm_gateway.logging;

import com.gateway.llm_gateway.config.GatewayProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Enforces bounded database growth for semantic_cache (expired TTL rows) and
 * request_logs (retention window) using bounded batch deletes so PostgreSQL
 * tables and HNSW indexes stay fast without long table locks.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DataRetentionJob {

    private final JdbcTemplate jdbcTemplate;
    private final GatewayProperties gatewayProperties;

    @Scheduled(fixedDelayString = "${gateway.retention.cleanup-interval-ms:600000}", initialDelay = 120_000)
    public void runCleanup() {
        GatewayProperties.Retention cfg = gatewayProperties.getRetention();
        if (!cfg.isEnabled()) {
            return;
        }
        try {
            int expiredCache = purgeExpiredCacheEntries(Math.max(100, cfg.getBatchSize()));
            int oldLogs = purgeOldRequestLogs(Math.max(1, cfg.getRequestLogsDays()), Math.max(100, cfg.getBatchSize()));
            if (expiredCache > 0 || oldLogs > 0) {
                log.info("Data retention cleanup removed {} expired cache entries and {} old request logs",
                        expiredCache, oldLogs);
            }
        } catch (Exception e) {
            log.warn("Data retention cleanup failed (will retry next cycle): {}", e.getMessage());
        }
    }

    public int purgeExpiredCacheEntries(int batchSize) {
        return jdbcTemplate.update("""
                DELETE FROM semantic_cache
                WHERE id IN (
                    SELECT id FROM semantic_cache
                    WHERE expires_at IS NOT NULL AND expires_at <= NOW()
                    LIMIT ?
                )
                """, batchSize);
    }

    public int purgeOldRequestLogs(int retentionDays, int batchSize) {
        return jdbcTemplate.update("""
                DELETE FROM request_logs
                WHERE id IN (
                    SELECT id FROM request_logs
                    WHERE created_at < NOW() - (? || ' days')::INTERVAL
                    LIMIT ?
                )
                """, retentionDays, batchSize);
    }
}

