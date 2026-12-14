package com.gateway.llm_gateway.auth;

import com.gateway.llm_gateway.entity.ApiKey;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.repository.ApiKeyRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ApiKeyServiceTest {

    @Mock
    private ApiKeyRepository apiKeyRepository;

    private ApiKeyService apiKeyService;

    @BeforeEach
    void setUp() {
        apiKeyService = new ApiKeyService(apiKeyRepository);
    }

    @Test
    @DisplayName("Should return tenant when valid API key is provided and cache the result")
    void authenticateValidKey() {
        String rawKey = "lgk_live_test1234567890abcdef";
        String hash = apiKeyService.hashKey(rawKey);

        Tenant tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .name("test-tenant")
                .rpmLimit(60)
                .build();

        ApiKey apiKey = ApiKey.builder()
                .tenant(tenant)
                .keyHash(hash)
                .active(true)
                .build();

        when(apiKeyRepository.findActiveByKeyHashWithTenant(hash)).thenReturn(Optional.of(apiKey));

        // First call - queries DB
        Optional<Tenant> result1 = apiKeyService.authenticate(rawKey);
        assertTrue(result1.isPresent());
        assertEquals("test-tenant", result1.get().getName());
        verify(apiKeyRepository, times(1)).findActiveByKeyHashWithTenant(hash);

        // Second call - served from Caffeine positive cache (no second DB query)
        Optional<Tenant> result2 = apiKeyService.authenticate(rawKey);
        assertTrue(result2.isPresent());
        verify(apiKeyRepository, times(1)).findActiveByKeyHashWithTenant(hash);
    }

    @Test
    @DisplayName("Should return empty and negative-cache invalid keys")
    void authenticateInvalidKey() {
        String rawKey = "lgk_live_invalidkey";
        String hash = apiKeyService.hashKey(rawKey);

        when(apiKeyRepository.findActiveByKeyHashWithTenant(hash)).thenReturn(Optional.empty());

        // First call - misses DB
        Optional<Tenant> result1 = apiKeyService.authenticate(rawKey);
        assertTrue(result1.isEmpty());
        verify(apiKeyRepository, times(1)).findActiveByKeyHashWithTenant(hash);

        // Second call - served from negative cache (no DB hit)
        Optional<Tenant> result2 = apiKeyService.authenticate(rawKey);
        assertTrue(result2.isEmpty());
        verify(apiKeyRepository, times(1)).findActiveByKeyHashWithTenant(hash);
    }

    @Test
    @DisplayName("Should return empty for null or blank key")
    void authenticateBlankKey() {
        assertTrue(apiKeyService.authenticate(null).isEmpty());
        assertTrue(apiKeyService.authenticate("").isEmpty());
        assertTrue(apiKeyService.authenticate("   ").isEmpty());
        verify(apiKeyRepository, never()).findActiveByKeyHashWithTenant(anyString());
    }
}
