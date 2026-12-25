package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.auth.ApiKeyService;
import com.gateway.llm_gateway.entity.ApiKey;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.logging.TenantUsageService;
import com.gateway.llm_gateway.repository.ApiKeyRepository;
import com.gateway.llm_gateway.repository.TenantRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Operator endpoints for managing tenants and issuing/revoking tenant API keys.
 * Protected by AdminTokenAuthenticationFilter (ROLE_ADMIN).
 */
@RestController
@RequestMapping("/admin/tenants")
@Slf4j
public class AdminTenantController {

    private static final String KEY_PREFIX = "lgk_live_";
    private static final String BASE62_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final int KEY_RANDOM_LENGTH = 32;

    private final TenantRepository tenantRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final ApiKeyService apiKeyService;
    private final TenantUsageService tenantUsageService;
    private final SecureRandom secureRandom = new SecureRandom();

    public AdminTenantController(TenantRepository tenantRepository,
                                 ApiKeyRepository apiKeyRepository,
                                 ApiKeyService apiKeyService) {
        this(tenantRepository, apiKeyRepository, apiKeyService, null);
    }

    @Autowired
    public AdminTenantController(TenantRepository tenantRepository,
                                 ApiKeyRepository apiKeyRepository,
                                 ApiKeyService apiKeyService,
                                 TenantUsageService tenantUsageService) {
        this.tenantRepository = tenantRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.apiKeyService = apiKeyService;
        this.tenantUsageService = tenantUsageService;
    }

    @PostMapping
    public ResponseEntity<?> createTenant(@Valid @RequestBody TenantCreateRequest req) {
        if (tenantRepository.findByName(req.getName().trim()).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(errorBody(
                    "invalid_request", "Tenant already exists: " + req.getName()));
        }

        Tenant tenant = Tenant.builder()
                .name(req.getName().trim())
                .plan(req.getPlan() != null ? req.getPlan() : "free")
                .rpmLimit(req.getRpmLimit() != null ? req.getRpmLimit() : 60)
                .tpmLimit(req.getTpmLimit() != null ? req.getTpmLimit() : 40000)
                .monthlyTokenBudget(req.getMonthlyTokenBudget() != null ? req.getMonthlyTokenBudget() : 1_000_000L)
                .build();

        Tenant saved = tenantRepository.save(tenant);
        log.info("AUDIT action=tenant.create tenantId={} name={} plan={} rpm={} tpm={} budget={}",
                saved.getId(), saved.getName(), saved.getPlan(),
                saved.getRpmLimit(), saved.getTpmLimit(), saved.getMonthlyTokenBudget());
        return ResponseEntity.status(HttpStatus.CREATED).body(toTenantView(saved));
    }

    @GetMapping
    public List<TenantView> listTenants() {
        return tenantRepository.findAll(Sort.by(Sort.Direction.ASC, "createdAt"))
                .stream()
                .map(this::toTenantView)
                .toList();
    }

    @GetMapping("/{tenantId}")
    public ResponseEntity<?> getTenant(@PathVariable UUID tenantId) {
        return tenantRepository.findById(tenantId)
                .<ResponseEntity<?>>map(t -> ResponseEntity.ok(toTenantView(t)))
                .orElseGet(() -> notFound("Tenant not found: " + tenantId));
    }

    @PatchMapping("/{tenantId}")
    public ResponseEntity<?> updateTenant(@PathVariable UUID tenantId,
                                          @Valid @RequestBody TenantUpdateRequest req) {
        if (req.isEmpty()) {
            return ResponseEntity.badRequest().body(errorBody(
                    "invalid_request", "At least one field must be provided"));
        }

        return tenantRepository.findById(tenantId)
                .<ResponseEntity<?>>map(tenant -> {
                    if (req.getPlan() != null) tenant.setPlan(req.getPlan());
                    if (req.getRpmLimit() != null) tenant.setRpmLimit(req.getRpmLimit());
                    if (req.getTpmLimit() != null) tenant.setTpmLimit(req.getTpmLimit());
                    if (req.getMonthlyTokenBudget() != null) tenant.setMonthlyTokenBudget(req.getMonthlyTokenBudget());
                    Tenant saved = tenantRepository.save(tenant);
                    apiKeyService.evictByTenantId(tenantId);
                    log.info("AUDIT action=tenant.update tenantId={} plan={} rpm={} tpm={} budget={}",
                            saved.getId(), saved.getPlan(), saved.getRpmLimit(),
                            saved.getTpmLimit(), saved.getMonthlyTokenBudget());
                    return ResponseEntity.ok(toTenantView(saved));
                })
                .orElseGet(() -> notFound("Tenant not found: " + tenantId));
    }

    @GetMapping("/{tenantId}/usage")
    public ResponseEntity<?> getTenantUsage(@PathVariable UUID tenantId,
                                            @RequestParam Instant from,
                                            @RequestParam Instant to,
                                            @RequestParam(defaultValue = "day") String groupBy) {
        if (!tenantRepository.existsById(tenantId)) {
            return notFound("Tenant not found: " + tenantId);
        }
        if (tenantUsageService == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(errorBody("service_unavailable", "Usage reporting service unavailable"));
        }
        try {
            return ResponseEntity.ok(tenantUsageService.getUsageReport(tenantId, from, to, groupBy));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(errorBody("invalid_request", e.getMessage()));
        }
    }

    @PostMapping("/{tenantId}/keys")
    public ResponseEntity<?> createApiKey(@PathVariable UUID tenantId,
                                          @Valid @RequestBody ApiKeyCreateRequest req) {
        return tenantRepository.findById(tenantId)
                .<ResponseEntity<?>>map(tenant -> {
                    String rawKey = generateRawKey();
                    String keyHash = apiKeyService.hashKey(rawKey);
                    String displayPrefix = rawKey.substring(0, 12);

                    ApiKey saved = apiKeyRepository.save(ApiKey.builder()
                            .tenant(tenant)
                            .keyHash(keyHash)
                            .keyPrefix(displayPrefix)
                            .label(req.getLabel().trim())
                            .active(true)
                            .build());
                    log.info("AUDIT action=apikey.create tenantId={} keyId={} prefix={}",
                            tenant.getId(), saved.getId(), saved.getKeyPrefix());

                    return ResponseEntity.status(HttpStatus.CREATED).body(new ApiKeyCreatedView(
                            saved.getId(),
                            tenant.getId(),
                            saved.getLabel(),
                            saved.getKeyPrefix(),
                            saved.getActive(),
                            saved.getCreatedAt(),
                            rawKey
                    ));
                })
                .orElseGet(() -> notFound("Tenant not found: " + tenantId));
    }

    @GetMapping("/{tenantId}/keys")
    public ResponseEntity<?> listApiKeys(@PathVariable UUID tenantId) {
        if (!tenantRepository.existsById(tenantId)) {
            return notFound("Tenant not found: " + tenantId);
        }
        List<ApiKeyView> keys = apiKeyRepository.findAllByTenantIdOrderByCreatedAtDesc(tenantId)
                .stream()
                .map(k -> new ApiKeyView(
                        k.getId(),
                        tenantId,
                        k.getLabel(),
                        k.getKeyPrefix(),
                        k.getActive(),
                        k.getCreatedAt()
                ))
                .toList();
        return ResponseEntity.ok(keys);
    }

    @DeleteMapping("/{tenantId}/keys/{keyId}")
    public ResponseEntity<?> revokeApiKey(@PathVariable UUID tenantId, @PathVariable UUID keyId) {
        return apiKeyRepository.findByIdAndTenantId(keyId, tenantId)
                .<ResponseEntity<?>>map(apiKey -> {
                    apiKey.setActive(false);
                    apiKeyRepository.save(apiKey);
                    apiKeyService.evictByHash(apiKey.getKeyHash());
                    log.info("AUDIT action=apikey.revoke tenantId={} keyId={} prefix={}",
                            tenantId, keyId, apiKey.getKeyPrefix());
                    return ResponseEntity.noContent().build();
                })
                .orElseGet(() -> notFound("API key not found for tenant: " + keyId));
    }

    private String generateRawKey() {
        StringBuilder sb = new StringBuilder(KEY_PREFIX.length() + KEY_RANDOM_LENGTH);
        sb.append(KEY_PREFIX);
        for (int i = 0; i < KEY_RANDOM_LENGTH; i++) {
            sb.append(BASE62_CHARS.charAt(secureRandom.nextInt(BASE62_CHARS.length())));
        }
        return sb.toString();
    }

    private TenantView toTenantView(Tenant t) {
        return new TenantView(
                t.getId(), t.getName(), t.getPlan(),
                t.getRpmLimit(), t.getTpmLimit(),
                t.getMonthlyTokenBudget(), t.getCreatedAt()
        );
    }

    private ResponseEntity<Map<String, Object>> notFound(String message) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(errorBody("not_found", message));
    }

    private Map<String, Object> errorBody(String type, String message) {
        return Map.of("error", Map.of("type", type, "message", message));
    }

    public record TenantView(
            UUID id,
            String name,
            String plan,
            Integer rpmLimit,
            Integer tpmLimit,
            Long monthlyTokenBudget,
            Instant createdAt
    ) {}

    public record ApiKeyView(
            UUID id,
            UUID tenantId,
            String label,
            String prefix,
            Boolean active,
            Instant createdAt
    ) {}

    public record ApiKeyCreatedView(
            UUID id,
            UUID tenantId,
            String label,
            String prefix,
            Boolean active,
            Instant createdAt,
            String key
    ) {}

    @Data
    public static class TenantCreateRequest {
        @NotBlank
        @Size(min = 1, max = 100)
        private String name;
        private String plan;
        @Min(1)
        private Integer rpmLimit;
        @Min(1)
        private Integer tpmLimit;
        private Long monthlyTokenBudget;
    }

    @Data
    public static class TenantUpdateRequest {
        private String plan;
        @Min(1)
        private Integer rpmLimit;
        @Min(1)
        private Integer tpmLimit;
        private Long monthlyTokenBudget;

        public boolean isEmpty() {
            return plan == null && rpmLimit == null && tpmLimit == null && monthlyTokenBudget == null;
        }
    }

    @Data
    public static class ApiKeyCreateRequest {
        @NotBlank
        @Size(max = 100)
        private String label;
    }
}
