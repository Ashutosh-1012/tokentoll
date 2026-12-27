package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.entity.Provider;
import com.gateway.llm_gateway.provider.ModelAliasResolver;
import com.gateway.llm_gateway.provider.ProviderHealthChecker;
import com.gateway.llm_gateway.provider.ProviderHealthChecker.ProviderHealthView;
import com.gateway.llm_gateway.repository.ProviderRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Operator endpoints for viewing, prioritizing, enabling/disabling providers,
 * and inspecting live health + circuit breaker states (docs/openapi.yaml).
 */
@RestController
@RequestMapping("/admin")
@Slf4j
public class AdminProviderController {

    private final ProviderRepository providerRepository;
    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final ProviderHealthChecker healthChecker;
    private final ModelAliasResolver modelAliasResolver;

    public AdminProviderController(ProviderRepository providerRepository,
                                   CircuitBreakerRegistry circuitBreakerRegistry,
                                   ProviderHealthChecker healthChecker) {
        this(providerRepository, circuitBreakerRegistry, healthChecker, null);
    }

    @Autowired
    public AdminProviderController(ProviderRepository providerRepository,
                                   CircuitBreakerRegistry circuitBreakerRegistry,
                                   ProviderHealthChecker healthChecker,
                                   ModelAliasResolver modelAliasResolver) {
        this.providerRepository = providerRepository;
        this.circuitBreakerRegistry = circuitBreakerRegistry;
        this.healthChecker = healthChecker;
        this.modelAliasResolver = modelAliasResolver;
    }

    @GetMapping("/providers")
    public List<ProviderView> listProviders() {
        return providerRepository.findAll(Sort.by(Sort.Direction.ASC, "priority"))
                .stream()
                .map(this::toView)
                .toList();
    }

    @PatchMapping("/providers/{providerId}")
    public ResponseEntity<?> updateProvider(@PathVariable String providerId,
                                            @RequestBody ProviderUpdateRequest update) {
        if (update.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", Map.of(
                    "type", "invalid_request",
                    "message", "At least one field (priority, enabled, costPer1kInput, costPer1kOutput) must be supplied"
            )));
        }

        return providerRepository.findById(providerId)
                .<ResponseEntity<?>>map(provider -> {
                    if (update.getPriority() != null) {
                        provider.setPriority(update.getPriority());
                    }
                    if (update.getEnabled() != null) {
                        provider.setEnabled(update.getEnabled());
                    }
                    if (update.getCostPer1kInput() != null) {
                        provider.setCostPer1kInput(update.getCostPer1kInput());
                    }
                    if (update.getCostPer1kOutput() != null) {
                        provider.setCostPer1kOutput(update.getCostPer1kOutput());
                    }
                    Provider saved = providerRepository.save(provider);
                    if (modelAliasResolver != null) {
                        modelAliasResolver.evictProviderCache();
                    }
                    log.info("AUDIT action=provider.update providerId={} enabled={} priority={}",
                            saved.getId(), saved.getEnabled(), saved.getPriority());
                    return ResponseEntity.ok(toView(saved));
                })
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", Map.of(
                        "type", "not_found",
                        "message", "Provider not found: " + providerId
                ))));
    }

    @PostMapping("/providers/{providerId}/reset")
    public ResponseEntity<?> resetProviderCircuit(@PathVariable String providerId) {
        return providerRepository.findById(providerId)
                .<ResponseEntity<?>>map(provider -> {
                    circuitBreakerRegistry.circuitBreaker(providerId).reset();
                    healthChecker.resetProvider(providerId);
                    if (modelAliasResolver != null) {
                        modelAliasResolver.evictProviderCache();
                    }
                    log.info("AUDIT action=provider.circuit_reset providerId={}", providerId);
                    return ResponseEntity.ok(toView(provider));
                })
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", Map.of(
                        "type", "not_found",
                        "message", "Provider not found: " + providerId
                ))));
    }

    @GetMapping("/health/providers")
    public List<ProviderHealthView> getProviderHealth() {
        return healthChecker.getHealthReport();
    }

    private ProviderView toView(Provider p) {
        String cbState = circuitBreakerRegistry.circuitBreaker(p.getId()).getState().name();
        return new ProviderView(
                p.getId(),
                p.getName(),
                p.getPriority(),
                p.getEnabled(),
                p.getCostPer1kInput(),
                p.getCostPer1kOutput(),
                cbState
        );
    }

    public record ProviderView(
            String id,
            String name,
            Integer priority,
            Boolean enabled,
            BigDecimal costPer1kInput,
            BigDecimal costPer1kOutput,
            String circuitState
    ) {}

    @Data
    public static class ProviderUpdateRequest {
        private Integer priority;
        private Boolean enabled;
        private BigDecimal costPer1kInput;
        private BigDecimal costPer1kOutput;

        public boolean isEmpty() {
            return priority == null && enabled == null
                    && costPer1kInput == null && costPer1kOutput == null;
        }
    }
}
