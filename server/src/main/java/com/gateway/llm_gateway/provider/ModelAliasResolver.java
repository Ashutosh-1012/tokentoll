package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.config.GatewayProperties.ModelTarget;
import com.gateway.llm_gateway.entity.Provider;
import com.gateway.llm_gateway.repository.ProviderRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Resolves a client's requested model string into an ordered list of
 * enabled (providerId, upstreamModel) candidates.
 *
 * HOW RESOLUTION WORKS:
 * 1. If the requested model is a configured alias (e.g. "default-small"),
 *    load its candidate targets from gateway.models.<alias>.
 * 2. Otherwise, infer the provider from the raw model prefix (e.g. "gpt-" -> openai,
 *    "llama" -> ollama, "mock" -> mock) so direct model names still work.
 * 3. Filter out providers disabled in the database (providers.enabled = false)
 *    and sort remaining candidates by DB priority (lower number = higher priority),
 *    preserving configured alias order as a tie-breaker.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ModelAliasResolver {

    private static final String PROVIDERS_CACHE_KEY = "all";

    private final GatewayProperties gatewayProperties;
    private final ProviderRepository providerRepository;

    private final Cache<String, Map<String, Provider>> providerCache = Caffeine.newBuilder()
            .expireAfterWrite(5, TimeUnit.SECONDS)
            .maximumSize(1)
            .build();

    public void evictProviderCache() {
        providerCache.invalidate(PROVIDERS_CACHE_KEY);
    }

    public List<ModelTarget> resolveCandidates(String requestedModel) {
        String configuredStrategy = gatewayProperties.getRouting() != null
                ? gatewayProperties.getRouting().getStrategy()
                : "priority";
        return resolveCandidates(requestedModel, configuredStrategy);
    }

    public List<ModelTarget> resolveCandidates(String requestedModel, String routingStrategyOverride) {
        List<ModelTarget> configuredTargets = lookupConfiguredTargets(requestedModel);

        Map<String, Provider> dbProviders = loadProviderMetadataSafe();
        if (dbProviders.isEmpty()) {
            return configuredTargets;
        }

        boolean costAware = isCostAwareStrategy(routingStrategyOverride);

        // Preserve alias order index for stable tie-breaking when priorities/costs match
        List<IndexedTarget> eligible = new ArrayList<>();
        for (int i = 0; i < configuredTargets.size(); i++) {
            ModelTarget target = configuredTargets.get(i);
            Provider dbProvider = dbProviders.get(target.getProvider());

            if (dbProvider != null && Boolean.FALSE.equals(dbProvider.getEnabled())) {
                log.debug("Skipping disabled provider '{}' for model '{}'", target.getProvider(), requestedModel);
                continue;
            }

            int priority = dbProvider != null && dbProvider.getPriority() != null
                    ? dbProvider.getPriority()
                    : (i + 1) * 100;
            BigDecimal totalCostPer1k = computeTotalCostPer1k(dbProvider);
            eligible.add(new IndexedTarget(target, priority, totalCostPer1k, i));
        }

        if (costAware) {
            eligible.sort(Comparator.comparing(IndexedTarget::totalCostPer1k)
                    .thenComparingInt(IndexedTarget::priority)
                    .thenComparingInt(IndexedTarget::aliasOrder));
        } else {
            eligible.sort(Comparator.comparingInt(IndexedTarget::priority)
                    .thenComparingInt(IndexedTarget::aliasOrder));
        }

        return eligible.stream().map(IndexedTarget::target).toList();
    }

    public String resolveEffectiveStrategy(String overrideStrategy) {
        if (overrideStrategy != null && !overrideStrategy.isBlank()) {
            return overrideStrategy.trim().toLowerCase(Locale.ROOT);
        }
        return (gatewayProperties.getRouting() != null && gatewayProperties.getRouting().getStrategy() != null)
                ? gatewayProperties.getRouting().getStrategy().trim().toLowerCase(Locale.ROOT)
                : "priority";
    }

    private boolean isCostAwareStrategy(String strategy) {
        return "cost".equalsIgnoreCase(resolveEffectiveStrategy(strategy));
    }

    private BigDecimal computeTotalCostPer1k(Provider provider) {
        if (provider == null) {
            return BigDecimal.valueOf(Double.MAX_VALUE);
        }
        BigDecimal in = provider.getCostPer1kInput() != null ? provider.getCostPer1kInput() : BigDecimal.ZERO;
        BigDecimal out = provider.getCostPer1kOutput() != null ? provider.getCostPer1kOutput() : BigDecimal.ZERO;
        return in.add(out);
    }

    private List<ModelTarget> lookupConfiguredTargets(String requestedModel) {
        Map<String, List<ModelTarget>> aliases = gatewayProperties.getModels();
        if (aliases != null && aliases.containsKey(requestedModel)) {
            List<ModelTarget> targets = aliases.get(requestedModel);
            if (targets != null && !targets.isEmpty()) {
                return targets;
            }
        }
        return inferDirectTargets(requestedModel);
    }

    private List<ModelTarget> inferDirectTargets(String requestedModel) {
        String lower = requestedModel == null ? "" : requestedModel.toLowerCase();
        if (lower.startsWith("mock")) {
            return List.of(new ModelTarget("mock", requestedModel));
        }
        if (lower.startsWith("gpt-") || lower.startsWith("o1") || lower.startsWith("o3")) {
            return List.of(
                    new ModelTarget("openai", requestedModel),
                    new ModelTarget("mock", requestedModel)
            );
        }
        if (lower.startsWith("llama") || lower.startsWith("mistral") || lower.startsWith("qwen")) {
            return List.of(
                    new ModelTarget("ollama", requestedModel),
                    new ModelTarget("mock", requestedModel)
            );
        }
        // Unknown model name: try configured providers in default fallback order
        return List.of(
                new ModelTarget("openai", requestedModel),
                new ModelTarget("ollama", requestedModel),
                new ModelTarget("mock", requestedModel)
        );
    }

    private Map<String, Provider> loadProviderMetadataSafe() {
        Map<String, Provider> cached = providerCache.getIfPresent(PROVIDERS_CACHE_KEY);
        if (cached != null) {
            return cached;
        }
        try {
            Map<String, Provider> loaded = providerRepository.findAll().stream()
                    .collect(Collectors.toMap(Provider::getId, Function.identity(), (a, b) -> a));
            providerCache.put(PROVIDERS_CACHE_KEY, loaded);
            return loaded;
        } catch (Exception e) {
            // Failure Scenario 9: if Postgres is temporarily unreachable, fall back to static config order
            log.warn("Could not read providers from DB, using static alias order: {}", e.getMessage());
            return Map.of();
        }
    }

    private record IndexedTarget(ModelTarget target, int priority, BigDecimal totalCostPer1k, int aliasOrder) {}
}
