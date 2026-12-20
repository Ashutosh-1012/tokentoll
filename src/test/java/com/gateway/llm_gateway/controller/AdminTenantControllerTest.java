package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.auth.ApiKeyService;
import com.gateway.llm_gateway.entity.ApiKey;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.repository.ApiKeyRepository;
import com.gateway.llm_gateway.repository.TenantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminTenantControllerTest {

    @Mock
    private TenantRepository tenantRepository;

    @Mock
    private ApiKeyRepository apiKeyRepository;

    private ApiKeyService apiKeyService;
    private AdminTenantController controller;

    @BeforeEach
    void setUp() {
        apiKeyService = spy(new ApiKeyService(apiKeyRepository));
        controller = new AdminTenantController(tenantRepository, apiKeyRepository, apiKeyService);
    }

    @Test
    @DisplayName("Creates new tenant and rejects duplicate tenant name")
    void createTenantAndRejectDuplicate() {
        AdminTenantController.TenantCreateRequest req = new AdminTenantController.TenantCreateRequest();
        req.setName("acme-corp");
        req.setPlan("pro");

        when(tenantRepository.findByName("acme-corp")).thenReturn(Optional.empty());
        when(tenantRepository.save(any())).thenAnswer(inv -> {
            Tenant t = inv.getArgument(0);
            t.setId(UUID.randomUUID());
            return t;
        });

        ResponseEntity<?> created = controller.createTenant(req);
        assertEquals(HttpStatus.CREATED, created.getStatusCode());

        when(tenantRepository.findByName("acme-corp")).thenReturn(Optional.of(Tenant.builder().name("acme-corp").build()));
        ResponseEntity<?> conflict = controller.createTenant(req);
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
    }

    @Test
    @DisplayName("Issues CSPRNG API key once and stores only SHA-256 hash")
    void createApiKeyReturnsRawOnceAndStoresHash() {
        UUID tenantId = UUID.randomUUID();
        Tenant tenant = Tenant.builder().id(tenantId).name("acme-corp").build();

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(apiKeyRepository.save(any())).thenAnswer(inv -> {
            ApiKey k = inv.getArgument(0);
            k.setId(UUID.randomUUID());
            return k;
        });

        AdminTenantController.ApiKeyCreateRequest req = new AdminTenantController.ApiKeyCreateRequest();
        req.setLabel("prod-key");

        ResponseEntity<?> response = controller.createApiKey(tenantId, req);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        AdminTenantController.ApiKeyCreatedView view = (AdminTenantController.ApiKeyCreatedView) response.getBody();
        assertNotNull(view);
        assertTrue(view.key().startsWith("lgk_live_"));
        assertEquals(41, view.key().length());

        ArgumentCaptor<ApiKey> savedCaptor = ArgumentCaptor.forClass(ApiKey.class);
        verify(apiKeyRepository).save(savedCaptor.capture());
        assertEquals(apiKeyService.hashKey(view.key()), savedCaptor.getValue().getKeyHash());
        assertNotEquals(view.key(), savedCaptor.getValue().getKeyHash());
    }

    @Test
    @DisplayName("Revoking an API key marks it inactive and evicts auth cache")
    void revokeApiKeyEvictsCache() {
        UUID tenantId = UUID.randomUUID();
        UUID keyId = UUID.randomUUID();
        ApiKey existing = ApiKey.builder()
                .id(keyId)
                .tenant(Tenant.builder().id(tenantId).name("acme").build())
                .keyHash("abc123hash")
                .keyPrefix("lgk_live_abc")
                .label("dev")
                .active(true)
                .build();

        when(apiKeyRepository.findByIdAndTenantId(keyId, tenantId)).thenReturn(Optional.of(existing));
        when(apiKeyRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ResponseEntity<?> response = controller.revokeApiKey(tenantId, keyId);

        assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());
        assertFalse(existing.getActive());
        verify(apiKeyService).evictByHash("abc123hash");
    }

    @Test
    @DisplayName("Updating tenant limits evicts cached tenant entries immediately")
    void updateTenantEvictsTenantCache() {
        UUID tenantId = UUID.randomUUID();
        Tenant existing = Tenant.builder()
                .id(tenantId)
                .name("acme-corp")
                .plan("free")
                .rpmLimit(60)
                .tpmLimit(40000)
                .monthlyTokenBudget(1_000_000L)
                .build();

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(existing));
        when(tenantRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AdminTenantController.TenantUpdateRequest req = new AdminTenantController.TenantUpdateRequest();
        req.setRpmLimit(300);
        req.setTpmLimit(150000);

        ResponseEntity<?> response = controller.updateTenant(tenantId, req);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(300, existing.getRpmLimit());
        assertEquals(150000, existing.getTpmLimit());
        verify(apiKeyService).evictByTenantId(tenantId);
    }
}
