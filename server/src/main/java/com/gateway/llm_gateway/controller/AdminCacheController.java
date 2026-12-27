package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.cache.SemanticCacheService;
import com.gateway.llm_gateway.config.GatewayProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Admin endpoints for managing and inspecting the semantic cache.
 * Protected by ROLE_ADMIN in SecurityConfig (/admin/**).
 */
@RestController
@RequestMapping("/admin/cache")
@Slf4j
public class AdminCacheController {

    private final SemanticCacheService semanticCacheService;
    private final GatewayProperties gatewayProperties;

    public AdminCacheController(SemanticCacheService semanticCacheService) {
        this(semanticCacheService, null);
    }

    @Autowired
    public AdminCacheController(SemanticCacheService semanticCacheService,
                                GatewayProperties gatewayProperties) {
        this.semanticCacheService = semanticCacheService;
        this.gatewayProperties = gatewayProperties;
    }

    /**
     * Purges semantic cache entries globally or for a single tenant.
     *
     * @param tenantId optional tenant UUID; when omitted, purges all entries
     */
    @DeleteMapping
    public ResponseEntity<Map<String, Object>> purgeCache(
            @RequestParam(required = false) UUID tenantId) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (tenantId != null) {
            int deleted = semanticCacheService.purgeByTenant(tenantId);
            log.info("AUDIT action=cache.purge scope=tenant tenantId={} deleted={}", tenantId, deleted);
            body.put("deleted", deleted);
            body.put("scope", "tenant");
            body.put("tenantId", tenantId);
        } else {
            int deleted = semanticCacheService.purgeAll();
            log.info("AUDIT action=cache.purge scope=all deleted={}", deleted);
            body.put("deleted", deleted);
            body.put("scope", "all");
        }
        return ResponseEntity.ok(body);
    }

    /**
     * Returns active entry count, cumulative hit count, and live cache policy config.
     */
    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getCacheStats() {
        SemanticCacheService.CacheStats stats = semanticCacheService.getStats();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("activeEntries", stats.activeEntries());
        body.put("totalHits", stats.totalHits());
        if (gatewayProperties != null && gatewayProperties.getCache() != null) {
            GatewayProperties.Cache cfg = gatewayProperties.getCache();
            body.put("enabled", cfg.isEnabled());
            body.put("similarityThreshold", cfg.getSimilarityThreshold());
            body.put("maxTemperature", cfg.getMaxTemperature());
            body.put("ttlSeconds", cfg.getTtlSeconds());
            body.put("piiGuardEnabled", cfg.isPiiGuardEnabled());
            body.put("embeddingProvider", cfg.getEmbeddingProvider());
        }
        return ResponseEntity.ok(body);
    }
}
