package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.logging.TenantUsageService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/**
 * Operator endpoints exposing live gateway runtime configuration (non-secret)
 * and aggregate cross-tenant usage summaries for the Admin Console.
 * Protected by AdminTokenAuthenticationFilter (ROLE_ADMIN).
 */
@RestController
@RequestMapping("/admin")
public class AdminSystemController {

    private final GatewayProperties gatewayProperties;
    private final TenantUsageService tenantUsageService;
    private final boolean swaggerEnabled;
    private final String grafanaUrl;
    private final String prometheusUrl;

    public AdminSystemController(
            GatewayProperties gatewayProperties,
            TenantUsageService tenantUsageService,
            @Value("${springdoc.swagger-ui.enabled:false}") boolean swaggerEnabled,
            @Value("${gateway.ui.grafana-url:http://localhost:3000}") String grafanaUrl,
            @Value("${gateway.ui.prometheus-url:http://localhost:9090}") String prometheusUrl) {
        this.gatewayProperties = gatewayProperties;
        this.tenantUsageService = tenantUsageService;
        this.swaggerEnabled = swaggerEnabled;
        this.grafanaUrl = grafanaUrl;
        this.prometheusUrl = prometheusUrl;
    }

    @GetMapping("/system/info")
    public SystemInfoResponse getSystemInfo() {
        GatewayProperties.Cache cache = gatewayProperties.getCache();
        GatewayProperties.Kafka kafka = gatewayProperties.getKafka();
        List<String> modelAliases = gatewayProperties.getModels() == null
                ? List.of()
                : List.copyOf(gatewayProperties.getModels().keySet());

        return new SystemInfoResponse(
                gatewayProperties.getRouting() != null ? gatewayProperties.getRouting().getStrategy() : "priority",
                modelAliases,
                new CacheInfo(
                        cache.isEnabled(),
                        cache.getSimilarityThreshold(),
                        cache.getMaxTemperature(),
                        cache.getTtlSeconds(),
                        cache.isPiiGuardEnabled(),
                        cache.getEmbeddingProvider(),
                        cache.getOpenaiEmbeddingModel(),
                        cache.getOllamaEmbeddingModel()
                ),
                new KafkaInfo(
                        kafka.isEnabled(),
                        kafka.getWindowSeconds(),
                        kafka.getMinSamples(),
                        kafka.getErrorRateThreshold(),
                        kafka.getRateLimitThreshold(),
                        kafka.getLatencyP95ThresholdMs(),
                        kafka.getCostSpikeTokensThreshold(),
                        kafka.isAutoAnalyzeEnabled()
                ),
                new LinksInfo(
                        swaggerEnabled ? "/swagger-ui.html" : null,
                        grafanaUrl,
                        prometheusUrl
                )
        );
    }

    @GetMapping("/usage/summary")
    public ResponseEntity<?> getUsageSummary(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "hour") String groupBy) {
        Instant windowTo = to != null ? to : Instant.now();
        Instant windowFrom = from != null ? from : windowTo.minus(24, ChronoUnit.HOURS);
        try {
            return ResponseEntity.ok(tenantUsageService.getGlobalUsageReport(windowFrom, windowTo, groupBy));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", Map.of("type", "invalid_request", "message", e.getMessage())
            ));
        }
    }

    public record CacheInfo(
            boolean enabled,
            double similarityThreshold,
            double maxTemperature,
            long ttlSeconds,
            boolean piiGuardEnabled,
            String embeddingProvider,
            String openaiEmbeddingModel,
            String ollamaEmbeddingModel
    ) {}

    public record KafkaInfo(
            boolean enabled,
            int windowSeconds,
            int minSamples,
            double errorRateThreshold,
            double rateLimitThreshold,
            int latencyP95ThresholdMs,
            long costSpikeTokensThreshold,
            boolean autoAnalyzeEnabled
    ) {}

    public record LinksInfo(
            String swaggerUrl,
            String grafanaUrl,
            String prometheusUrl
    ) {}

    public record SystemInfoResponse(
            String routingStrategy,
            List<String> modelAliases,
            CacheInfo cache,
            KafkaInfo kafka,
            LinksInfo links
    ) {}
}
