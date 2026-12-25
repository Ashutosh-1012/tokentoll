package com.gateway.llm_gateway.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.gateway.llm_gateway.auth.TenantContext;
import com.gateway.llm_gateway.cache.EmbeddingClient;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.logging.AsyncUsageLogger;
import com.gateway.llm_gateway.observability.GatewayMetricsService;
import com.gateway.llm_gateway.ratelimit.RateLimitFilter;
import com.gateway.llm_gateway.ratelimit.RateLimitReservation;
import com.gateway.llm_gateway.ratelimit.RateLimiterService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * OpenAI-compatible embeddings endpoint (/v1/embeddings) defined in docs/openapi.yaml.
 * Delegates to EmbeddingClient (OpenAI / Ollama / deterministic local fallback) with
 * per-tenant rate-limit reconciliation, usage logging, and bounded metrics.
 */
@RestController
@RequestMapping("/v1")
@Slf4j
public class EmbeddingsController {

    private final EmbeddingClient embeddingClient;
    private final RateLimiterService rateLimiterService;
    private final AsyncUsageLogger asyncUsageLogger;
    private final GatewayMetricsService metricsService;

    public EmbeddingsController(EmbeddingClient embeddingClient,
                                RateLimiterService rateLimiterService,
                                AsyncUsageLogger asyncUsageLogger) {
        this(embeddingClient, rateLimiterService, asyncUsageLogger, GatewayMetricsService.noop());
    }

    @Autowired
    public EmbeddingsController(EmbeddingClient embeddingClient,
                                RateLimiterService rateLimiterService,
                                AsyncUsageLogger asyncUsageLogger,
                                GatewayMetricsService metricsService) {
        this.embeddingClient = embeddingClient;
        this.rateLimiterService = rateLimiterService;
        this.asyncUsageLogger = asyncUsageLogger;
        this.metricsService = metricsService != null ? metricsService : GatewayMetricsService.noop();
    }

    @PostMapping(
            value = "/embeddings",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<?> createEmbeddings(@Valid @RequestBody EmbeddingsRequest request,
                                              HttpServletRequest httpRequest,
                                              HttpServletResponse httpResponse) {
        Tenant tenant = TenantContext.getTenant();
        String requestId = resolveRequestId(httpRequest);
        RateLimitReservation reservation =
                (RateLimitReservation) httpRequest.getAttribute(RateLimitFilter.RESERVATION_ATTR);
        long startMs = System.currentTimeMillis();

        List<String> inputs = normalizeInputs(request.getInput());
        if (inputs.isEmpty() || inputs.size() > 128) {
            refundQuietly(tenant, reservation, httpResponse);
            return ResponseEntity.badRequest().body(errorBody(
                    "invalid_request",
                    inputs.isEmpty()
                            ? "'input' must be a non-empty string or array of 1-128 strings"
                            : "'input' array must contain at most 128 items",
                    requestId));
        }

        List<EmbeddingItem> items = new ArrayList<>(inputs.size());
        int totalPromptTokens = 0;

        for (int i = 0; i < inputs.size(); i++) {
            String text = inputs.get(i);
            totalPromptTokens += Math.max(1, (text.length() + 3) / 4);
            Optional<float[]> vecOpt = embeddingClient.embed(text);
            if (vecOpt.isEmpty()) {
                int latencyMs = (int) (System.currentTimeMillis() - startMs);
                refundQuietly(tenant, reservation, httpResponse);
                metricsService.recordRequest("none", request.getModel(), 503, "BYPASS", latencyMs);
                if (tenant != null) {
                    asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                            tenant.getId(), "embeddings", request.getModel(),
                            503, false, 0, 0, 0, latencyMs, "EMBEDDING_UNAVAILABLE"));
                }
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body(errorBody("provider_unavailable", "Embedding service unavailable", requestId));
            }
            items.add(new EmbeddingItem("embedding", i, vecOpt.get()));
        }

        int latencyMs = (int) (System.currentTimeMillis() - startMs);
        if (rateLimiterService != null) {
            OptionalLong updated = rateLimiterService.reconcile(tenant, reservation, totalPromptTokens, false);
            if (httpResponse != null && updated.isPresent() && !httpResponse.isCommitted()) {
                httpResponse.setHeader("X-RateLimit-Remaining-Tokens", String.valueOf(updated.getAsLong()));
            }
        }
        metricsService.recordRequest("mock", request.getModel(), 200, "BYPASS", latencyMs);
        metricsService.recordTokenUsage("mock", request.getModel(), totalPromptTokens, 0);

        if (tenant != null) {
            asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                    tenant.getId(), "embeddings", request.getModel(),
                    200, false, 0, totalPromptTokens, 0, latencyMs, null));
        }

        ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
        if (httpResponse == null || httpResponse.getHeader("X-Request-Id") == null) {
            builder.header("X-Request-Id", requestId);
        }
        return builder.body(new EmbeddingsResponse(
                "list",
                items,
                request.getModel(),
                new EmbeddingUsage(totalPromptTokens, totalPromptTokens)
        ));
    }

    private List<String> normalizeInputs(Object raw) {
        if (raw instanceof String s) {
            return s.isBlank() ? List.of() : List.of(s);
        }
        if (raw instanceof List<?> list) {
            List<String> out = new ArrayList<>(list.size());
            for (Object item : list) {
                if (item instanceof String s && !s.isBlank()) {
                    out.add(s);
                } else {
                    return List.of();
                }
            }
            return out;
        }
        return List.of();
    }

    private void refundQuietly(Tenant tenant, RateLimitReservation reservation, HttpServletResponse httpResponse) {
        if (rateLimiterService == null) {
            return;
        }
        OptionalLong refunded = rateLimiterService.refundAll(tenant, reservation);
        if (httpResponse != null && refunded.isPresent() && !httpResponse.isCommitted()) {
            httpResponse.setHeader("X-RateLimit-Remaining-Tokens", String.valueOf(refunded.getAsLong()));
        }
    }

    private Map<String, Object> errorBody(String type, String message, String requestId) {
        return Map.of("error", Map.of(
                "type", type,
                "message", message,
                "request_id", requestId
        ));
    }

    private String resolveRequestId(HttpServletRequest req) {
        Object attr = req != null ? req.getAttribute(RateLimitFilter.REQUEST_ID_ATTR) : null;
        return attr instanceof String s && !s.isBlank()
                ? s
                : "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    @Data
    public static class EmbeddingsRequest {
        @NotBlank
        private String model;
        @NotNull
        private Object input;
    }

    public record EmbeddingItem(String object, int index, float[] embedding) {}

    public record EmbeddingUsage(
            @JsonProperty("prompt_tokens") int promptTokens,
            @JsonProperty("total_tokens") int totalTokens
    ) {}

    public record EmbeddingsResponse(
            String object,
            List<EmbeddingItem> data,
            String model,
            EmbeddingUsage usage
    ) {}
}
