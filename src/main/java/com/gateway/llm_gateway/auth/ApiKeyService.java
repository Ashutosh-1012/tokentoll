package com.gateway.llm_gateway.auth;
import com.gateway.llm_gateway.entity.ApiKey;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.repository.ApiKeyRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@Slf4j
public class ApiKeyService {

    private final ApiKeyRepository apiKeyRepository;

    // Cache valid API keys for 60 seconds
    private final Cache<String, Tenant> validKeyCache = Caffeine.newBuilder()
            .expireAfterWrite(60, TimeUnit.SECONDS)
            .maximumSize(10_000)
            .build();

    // Cache invalid keys for 10 seconds to throttle bad-key brute-force attacks
    private final Cache<String, Boolean> invalidKeyCache = Caffeine.newBuilder()
            .expireAfterWrite(10, TimeUnit.SECONDS)
            .maximumSize(10_000)
            .build();

    public ApiKeyService(ApiKeyRepository apiKeyRepository) {
        this.apiKeyRepository = apiKeyRepository;
    }

    /**
     * Authenticates a raw API key.
     * Computes SHA-256 hash and resolves tenant using Caffeine cache with DB fallback.
     */
    public Optional<Tenant> authenticate(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return Optional.empty();
        }

        String keyHash = hashKey(rawKey.trim());

        // Check negative cache
        if (Boolean.TRUE.equals(invalidKeyCache.getIfPresent(keyHash))) {
            return Optional.empty();
        }

        // Check positive cache
        Tenant cachedTenant = validKeyCache.getIfPresent(keyHash);
        if (cachedTenant != null) {
            return Optional.of(cachedTenant);
        }

        // Database lookup
        Optional<ApiKey> apiKeyOpt = apiKeyRepository.findActiveByKeyHashWithTenant(keyHash);
        if (apiKeyOpt.isPresent()) {
            Tenant tenant = apiKeyOpt.get().getTenant();
            validKeyCache.put(keyHash, tenant);
            return Optional.of(tenant);
        } else {
            invalidKeyCache.put(keyHash, Boolean.TRUE);
            return Optional.empty();
        }
    }

    /**
     * Immediately invalidates a revoked key from the local auth cache.
     */
    public void evictByHash(String keyHash) {
        if (keyHash != null) {
            validKeyCache.invalidate(keyHash);
        }
    }

    /**
     * Evicts all cached API-key -> Tenant entries for a tenant after plan/limit updates
     * so updated RPM/TPM/budget settings apply immediately on this node.
     */
    public void evictByTenantId(UUID tenantId) {
        if (tenantId != null) {
            validKeyCache.asMap().values().removeIf(t -> tenantId.equals(t.getId()));
        }
    }

    /**
     * Compute SHA-256 hash of API key.
     */
    public String hashKey(String rawKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(rawKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
