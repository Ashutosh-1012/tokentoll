package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.cache.SemanticCacheService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@RequiredArgsConstructor
@Slf4j
public class AdminCacheController {

    private final SemanticCacheService semanticCacheService;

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
     * Returns active entry count and cumulative hit count for the semantic cache.
     */
    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getCacheStats() {
        SemanticCacheService.CacheStats stats = semanticCacheService.getStats();
        return ResponseEntity.ok(Map.of(
                "activeEntries", stats.activeEntries(),
                "totalHits", stats.totalHits()
        ));
    }
}
