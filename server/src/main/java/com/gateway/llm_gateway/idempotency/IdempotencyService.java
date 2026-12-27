package com.gateway.llm_gateway.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.entity.Tenant;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Stripe-style Redis idempotency support for POST /v1/chat/completions.
 *
 * Guarantees per-tenant exactly-once execution semantics across client retries:
 * - First request atomically claims idem:{tenantId}:{key} as IN_PROGRESS (SET NX EX).
 * - Retry with same key + same payload after completion replays the exact stored response.
 * - Retry with same key + different payload is rejected with 422 (payload mismatch).
 * - Concurrent duplicate while IN_PROGRESS is rejected with 409 (conflict).
 * - Upstream errors release the IN_PROGRESS lock so legitimate retries can proceed.
 * - Redis outages gracefully degrade (fail-open) without breaking chat traffic.
 */
@Service
@Slf4j
public class IdempotencyService {

    private static final String KEY_PREFIX = "idem:";
    private static final String STATE_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATE_COMPLETED = "COMPLETED";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final GatewayProperties gatewayProperties;

    public IdempotencyService(StringRedisTemplate redisTemplate,
                              ObjectMapper objectMapper,
                              GatewayProperties gatewayProperties) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.gatewayProperties = gatewayProperties;
    }

    public static IdempotencyService noop() {
        return new IdempotencyService(null, new ObjectMapper(), new GatewayProperties()) {
            @Override
            public ClaimResult begin(Tenant tenant, String rawKey, ChatCompletionRequest request) {
                return ClaimResult.bypass();
            }

            @Override
            public void complete(String redisKey,
                                 String requestHash,
                                 ChatCompletionResponse response,
                                 String providerId,
                                 String cacheStatus,
                                 Double similarity,
                                 int failovers) {
                // no-op
            }

            @Override
            public void release(String redisKey) {
                // no-op
            }
        };
    }

    public ClaimResult begin(Tenant tenant, String rawKey, ChatCompletionRequest request) {
        GatewayProperties.Idempotency cfg = gatewayProperties.getIdempotency();
        if (redisTemplate == null || cfg == null || !cfg.isEnabled() || tenant == null
                || rawKey == null || rawKey.isBlank()) {
            return ClaimResult.bypass();
        }

        String key = rawKey.trim();
        if (key.length() > cfg.getMaxKeyLength() || key.chars().anyMatch(c -> c <= 0x20 || c == 0x7f)) {
            throw new IllegalArgumentException(
                    "Idempotency-Key must be non-empty, printable, and at most "
                            + cfg.getMaxKeyLength() + " characters");
        }

        String redisKey = buildRedisKey(tenant.getId(), key);
        String requestHash = hashRequest(request);
        Duration inProgressTtl = Duration.ofSeconds(Math.max(5L, cfg.getInProgressTtlSeconds()));

        try {
            String placeholder = objectMapper.writeValueAsString(new StoredRecord(
                    STATE_IN_PROGRESS, requestHash, null, null, null, null, 0));

            Boolean claimed = redisTemplate.opsForValue().setIfAbsent(redisKey, placeholder, inProgressTtl);
            if (Boolean.TRUE.equals(claimed)) {
                return ClaimResult.acquired(redisKey, requestHash, key);
            }

            String existingJson = redisTemplate.opsForValue().get(redisKey);
            if (existingJson == null) {
                // Previous entry expired between SET NX and GET — attempt one clean reclaim
                Boolean reclaimed = redisTemplate.opsForValue().setIfAbsent(redisKey, placeholder, inProgressTtl);
                if (Boolean.TRUE.equals(reclaimed)) {
                    return ClaimResult.acquired(redisKey, requestHash, key);
                }
                return ClaimResult.conflict(key);
            }

            StoredRecord existing = objectMapper.readValue(existingJson, StoredRecord.class);
            if (!requestHash.equals(existing.requestHash())) {
                return ClaimResult.mismatch(key);
            }
            if (STATE_COMPLETED.equals(existing.state()) && existing.response() != null) {
                return ClaimResult.replay(key, existing);
            }
            return ClaimResult.conflict(key);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Idempotency Redis lookup failed for tenant {}; failing open: {}",
                    tenant.getName(), e.getMessage());
            return ClaimResult.bypass();
        }
    }

    public void complete(String redisKey,
                         String requestHash,
                         ChatCompletionResponse response,
                         String providerId,
                         String cacheStatus,
                         Double similarity,
                         int failovers) {
        if (redisTemplate == null || redisKey == null || response == null) {
            return;
        }
        try {
            long ttlSeconds = Math.max(60L, gatewayProperties.getIdempotency().getTtlSeconds());
            String json = objectMapper.writeValueAsString(new StoredRecord(
                    STATE_COMPLETED, requestHash, response, providerId, cacheStatus, similarity, failovers));
            redisTemplate.opsForValue().set(redisKey, json, Duration.ofSeconds(ttlSeconds));
        } catch (Exception e) {
            log.warn("Failed to persist completed idempotency record {}: {}", redisKey, e.getMessage());
            release(redisKey);
        }
    }

    public void release(String redisKey) {
        if (redisTemplate == null || redisKey == null) {
            return;
        }
        try {
            redisTemplate.delete(redisKey);
        } catch (Exception e) {
            log.warn("Failed to release in-progress idempotency key {}: {}", redisKey, e.getMessage());
        }
    }

    private String buildRedisKey(UUID tenantId, String key) {
        return KEY_PREFIX + tenantId + ":" + key;
    }

    private String hashRequest(ChatCompletionRequest request) {
        try {
            String canonical = objectMapper.writeValueAsString(request);
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Could not compute request fingerprint for Idempotency-Key", e);
        }
    }

    public enum Status {
        BYPASS,
        ACQUIRED,
        REPLAY,
        CONFLICT,
        MISMATCH
    }

    public record StoredRecord(
            String state,
            String requestHash,
            ChatCompletionResponse response,
            String providerId,
            String cacheStatus,
            Double similarity,
            int failovers
    ) {}

    public record ClaimResult(
            Status status,
            String redisKey,
            String requestHash,
            String clientKey,
            StoredRecord replayedRecord
    ) {
        public static ClaimResult bypass() {
            return new ClaimResult(Status.BYPASS, null, null, null, null);
        }

        public static ClaimResult acquired(String redisKey, String requestHash, String clientKey) {
            return new ClaimResult(Status.ACQUIRED, redisKey, requestHash, clientKey, null);
        }

        public static ClaimResult replay(String clientKey, StoredRecord record) {
            return new ClaimResult(Status.REPLAY, null, record.requestHash(), clientKey, record);
        }

        public static ClaimResult conflict(String clientKey) {
            return new ClaimResult(Status.CONFLICT, null, null, clientKey, null);
        }

        public static ClaimResult mismatch(String clientKey) {
            return new ClaimResult(Status.MISMATCH, null, null, clientKey, null);
        }
    }
}
