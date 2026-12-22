package com.gateway.llm_gateway.cache;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.dto.Choice;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.incident.SensitiveDataRedactor;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Tenant-isolated semantic cache backed by PostgreSQL + pgvector (HNSW cosine index).
 *
 * Lookup order (docs/component-design.md Section 4):
 * 1. Eligibility check (temperature <= maxTemperature, non-streaming, no tools,
 *    no Cache-Control: no-cache, and no PII/secret markers when PII guard is enabled).
 * 2. Exact SHA-256 prompt_hash match scoped to (tenant_id, model).
 * 3. Vector cosine similarity search (1 - (prompt_embedding <=> q)) scoped to (tenant_id, model),
 *    accepting only when similarity >= threshold and within lookupTimeoutMs.
 *
 * All lookup/embedding failures degrade gracefully to CacheLookupResult.miss() — never errors.
 */
@Service
@Slf4j
public class SemanticCacheService {

    private final JdbcTemplate jdbcTemplate;
    private volatile JdbcTemplate vectorLookupTemplate;
    private final EmbeddingClient embeddingClient;
    private final GatewayProperties gatewayProperties;
    private final ObjectMapper objectMapper;
    private final SensitiveDataRedactor redactor;
    private final MeterRegistry meterRegistry;

    @Autowired
    public SemanticCacheService(JdbcTemplate jdbcTemplate,
                                EmbeddingClient embeddingClient,
                                GatewayProperties gatewayProperties,
                                ObjectMapper objectMapper,
                                ObjectProvider<SensitiveDataRedactor> redactorProvider,
                                ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(jdbcTemplate, embeddingClient, gatewayProperties, objectMapper,
                redactorProvider.getIfAvailable(SensitiveDataRedactor::new),
                meterRegistryProvider.getIfAvailable());
    }

    public SemanticCacheService(JdbcTemplate jdbcTemplate,
                                EmbeddingClient embeddingClient,
                                GatewayProperties gatewayProperties,
                                ObjectMapper objectMapper,
                                MeterRegistry meterRegistry) {
        this(jdbcTemplate, embeddingClient, gatewayProperties, objectMapper,
                new SensitiveDataRedactor(), meterRegistry);
    }

    public SemanticCacheService(JdbcTemplate jdbcTemplate,
                                EmbeddingClient embeddingClient,
                                GatewayProperties gatewayProperties,
                                ObjectMapper objectMapper,
                                SensitiveDataRedactor redactor,
                                MeterRegistry meterRegistry) {
        this.jdbcTemplate = jdbcTemplate;
        this.embeddingClient = embeddingClient;
        this.gatewayProperties = gatewayProperties;
        this.objectMapper = objectMapper;
        this.redactor = redactor != null ? redactor : new SensitiveDataRedactor();
        this.meterRegistry = meterRegistry;
    }

    private JdbcTemplate resolveVectorLookupTemplate() {
        JdbcTemplate cached = this.vectorLookupTemplate;
        if (cached != null) {
            return cached;
        }
        if (jdbcTemplate != null && jdbcTemplate.getDataSource() != null) {
            JdbcTemplate bounded = new JdbcTemplate(jdbcTemplate.getDataSource());
            int timeoutSec = Math.max(1, (int) Math.ceil(gatewayProperties.getCache().getLookupTimeoutMs() / 1000.0));
            bounded.setQueryTimeout(timeoutSec);
            this.vectorLookupTemplate = bounded;
            return bounded;
        }
        return jdbcTemplate;
    }

    public CacheLookupResult lookup(Tenant tenant, ChatCompletionRequest request, String cacheControlHeader) {
        if (tenant == null || isTenantCacheDisabled(tenant) || !isEligibleForCache(request, cacheControlHeader)) {
            recordLookupMetric("bypass");
            return CacheLookupResult.bypass();
        }

        String normalizedPrompt = buildCanonicalPrompt(request);
        String promptHash = computePromptHash(request, normalizedPrompt);
        UUID tenantId = tenant.getId();
        String model = request.getModel();

        try {
            // 1. Exact SHA-256 match
            Optional<CachedRow> exact = findExactMatch(tenantId, model, promptHash);
            if (exact.isPresent()) {
                ChatCompletionResponse cached = objectMapper.readValue(exact.get().responseJson(), ChatCompletionResponse.class);
                incrementHitCountQuietly(exact.get().id());
                recordLookupMetric("hit");
                return CacheLookupResult.hit(cached, 1.0);
            }

            // 2. Semantic vector similarity lookup
            Optional<float[]> embeddingOpt = embeddingClient.embed(normalizedPrompt);
            if (embeddingOpt.isEmpty()) {
                recordLookupMetric("miss");
                return CacheLookupResult.miss(promptHash, null);
            }

            float[] queryVec = embeddingOpt.get();
            long startMs = System.currentTimeMillis();
            Optional<SemanticRow> nearest = findNearestMatch(tenantId, model, queryVec);
            long elapsedMs = System.currentTimeMillis() - startMs;

            if (elapsedMs > gatewayProperties.getCache().getLookupTimeoutMs()) {
                log.warn("Semantic cache lookup exceeded {}ms budget ({}ms); treating as miss",
                        gatewayProperties.getCache().getLookupTimeoutMs(), elapsedMs);
                recordLookupMetric("miss");
                return CacheLookupResult.miss(promptHash, queryVec);
            }

            if (nearest.isPresent()
                    && nearest.get().similarity() >= gatewayProperties.getCache().getSimilarityThreshold()) {
                ChatCompletionResponse cached = objectMapper.readValue(nearest.get().responseJson(), ChatCompletionResponse.class);
                incrementHitCountQuietly(nearest.get().id());
                recordLookupMetric("hit");
                return CacheLookupResult.hit(cached, nearest.get().similarity());
            }

            recordLookupMetric("miss");
            return CacheLookupResult.miss(promptHash, queryVec);
        } catch (Exception e) {
            log.warn("Semantic cache lookup failed for tenant {}; treating as miss: {}",
                    tenant.getName(), e.getMessage());
            recordLookupMetric("miss");
            return CacheLookupResult.miss(promptHash, null);
        }
    }

    @Async
    public void putAsync(Tenant tenant,
                         ChatCompletionRequest request,
                         CacheLookupResult lookupResult,
                         ChatCompletionResponse response) {
        if (tenant == null || request == null || lookupResult == null || response == null) {
            return;
        }
        if (lookupResult.status() != CacheLookupResult.CacheStatus.MISS || lookupResult.promptHash() == null) {
            return;
        }
        if (!isFinishReasonStop(response)) {
            return;
        }

        try {
            float[] embedding = lookupResult.embedding();
            if (embedding == null) {
                embedding = embeddingClient.embed(buildCanonicalPrompt(request)).orElse(null);
            }

            String responseJson = objectMapper.writeValueAsString(response);
            String vectorLiteral = embedding != null ? EmbeddingClient.toPgVectorLiteral(embedding) : null;
            long ttlSeconds = Math.max(60L, gatewayProperties.getCache().getTtlSeconds());
            Timestamp expiresAt = Timestamp.from(Instant.now().plusSeconds(ttlSeconds));

            jdbcTemplate.update("""
                    INSERT INTO semantic_cache (tenant_id, model, prompt_hash, prompt_embedding, response, expires_at)
                    VALUES (?, ?, ?, CAST(? AS vector), CAST(? AS jsonb), ?)
                    ON CONFLICT (tenant_id, model, prompt_hash)
                    DO UPDATE SET response = EXCLUDED.response,
                                  prompt_embedding = COALESCE(EXCLUDED.prompt_embedding, semantic_cache.prompt_embedding),
                                  expires_at = EXCLUDED.expires_at
                    """,
                    tenant.getId(),
                    request.getModel(),
                    lookupResult.promptHash(),
                    vectorLiteral,
                    responseJson,
                    expiresAt
            );
        } catch (Exception e) {
            log.warn("Async semantic cache write failed for tenant {}: {}", tenant.getName(), e.getMessage());
        }
    }

    public int purgeAll() {
        return jdbcTemplate.update("DELETE FROM semantic_cache");
    }

    public int purgeByTenant(UUID tenantId) {
        return jdbcTemplate.update("DELETE FROM semantic_cache WHERE tenant_id = ?", tenantId);
    }

    public CacheStats getStats() {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*), COALESCE(SUM(hit_count), 0) FROM semantic_cache WHERE expires_at IS NULL OR expires_at > NOW()",
                (rs, rowNum) -> new CacheStats(rs.getLong(1), rs.getLong(2))
        );
    }

    private boolean isTenantCacheDisabled(Tenant tenant) {
        List<String> disabled = gatewayProperties.getCache().getDisabledTenants();
        if (disabled == null || disabled.isEmpty() || tenant.getName() == null) {
            return false;
        }
        return disabled.stream().anyMatch(name -> name != null && name.equalsIgnoreCase(tenant.getName()));
    }

    public boolean isEligibleForCache(ChatCompletionRequest request, String cacheControlHeader) {
        GatewayProperties.Cache cfg = gatewayProperties.getCache();
        if (!cfg.isEnabled() || request == null) {
            return false;
        }
        if (cacheControlHeader != null) {
            String cc = cacheControlHeader.toLowerCase(Locale.ROOT);
            if (cc.contains("no-cache") || cc.contains("no-store")) {
                return false;
            }
        }
        if (Boolean.TRUE.equals(request.getStream())) {
            return false;
        }
        if (request.getTemperature() != null && request.getTemperature() > cfg.getMaxTemperature()) {
            return false;
        }
        if ((request.getTools() != null && !request.getTools().isEmpty()) || request.getToolChoice() != null) {
            return false;
        }
        if (cfg.isPiiGuardEnabled() && containsPiiOrSecrets(request)) {
            return false;
        }
        return true;
    }

    private boolean containsPiiOrSecrets(ChatCompletionRequest request) {
        if (request.getMessages() == null) {
            return false;
        }
        for (ChatMessage msg : request.getMessages()) {
            String content = msg.getContent();
            if (content != null && redactor.containsSensitiveData(content)) {
                return true;
            }
        }
        return false;
    }

    private boolean isFinishReasonStop(ChatCompletionResponse response) {
        List<Choice> choices = response.getChoices();
        if (choices == null || choices.isEmpty()) {
            return false;
        }
        return "stop".equalsIgnoreCase(choices.get(0).getFinishReason());
    }

    private Optional<CachedRow> findExactMatch(UUID tenantId, String model, String promptHash) {
        List<CachedRow> rows = jdbcTemplate.query("""
                SELECT id, response::text
                FROM semantic_cache
                WHERE tenant_id = ?
                  AND model = ?
                  AND prompt_hash = ?
                  AND (expires_at IS NULL OR expires_at > NOW())
                LIMIT 1
                """,
                (rs, rowNum) -> new CachedRow(UUID.fromString(rs.getString(1)), rs.getString(2)),
                tenantId, model, promptHash
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private Optional<SemanticRow> findNearestMatch(UUID tenantId, String model, float[] queryVec) {
        String vectorLiteral = EmbeddingClient.toPgVectorLiteral(queryVec);
        List<SemanticRow> rows = resolveVectorLookupTemplate().query("""
                SELECT id, response::text, 1 - (prompt_embedding <=> CAST(? AS vector)) AS similarity
                FROM semantic_cache
                WHERE tenant_id = ?
                  AND model = ?
                  AND prompt_embedding IS NOT NULL
                  AND (expires_at IS NULL OR expires_at > NOW())
                ORDER BY prompt_embedding <=> CAST(? AS vector)
                LIMIT 1
                """,
                (rs, rowNum) -> new SemanticRow(
                        UUID.fromString(rs.getString(1)),
                        rs.getString(2),
                        rs.getDouble(3)
                ),
                vectorLiteral, tenantId, model, vectorLiteral
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    private void incrementHitCountQuietly(UUID cacheId) {
        try {
            jdbcTemplate.update("UPDATE semantic_cache SET hit_count = hit_count + 1 WHERE id = ?", cacheId);
        } catch (Exception ignored) {
            // Non-critical stat update
        }
    }

    public String buildCanonicalPrompt(ChatCompletionRequest request) {
        StringBuilder sb = new StringBuilder();
        if (request.getMessages() != null) {
            for (ChatMessage msg : request.getMessages()) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                String role = msg.getRole() != null ? msg.getRole().trim().toLowerCase(Locale.ROOT) : "";
                String content = msg.getContent() != null ? msg.getContent().trim().replaceAll("\\s+", " ") : "";
                sb.append(role).append(": ").append(content);
            }
        }
        return sb.toString();
    }

    public String computePromptHash(ChatCompletionRequest request, String canonicalPrompt) {
        String material = (request.getModel() != null ? request.getModel() : "")
                + "|t=" + (request.getTemperature() != null ? request.getTemperature() : 1.0)
                + "|m=" + (request.getMaxTokens() != null ? request.getMaxTokens() : "")
                + "|" + canonicalPrompt;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private void recordLookupMetric(String result) {
        if (meterRegistry != null) {
            meterRegistry.counter("gateway.cache.lookups", "result", result).increment();
        }
    }

    record CachedRow(UUID id, String responseJson) {}
    record SemanticRow(UUID id, String responseJson, double similarity) {}
    public record CacheStats(long activeEntries, long totalHits) {}
}
