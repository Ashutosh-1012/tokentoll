package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.auth.TenantContext;
import com.gateway.llm_gateway.cache.CacheLookupResult;
import com.gateway.llm_gateway.cache.SemanticCacheService;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.Usage;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.idempotency.IdempotencyService;
import com.gateway.llm_gateway.idempotency.IdempotencyService.ClaimResult;
import com.gateway.llm_gateway.logging.AsyncUsageLogger;
import com.gateway.llm_gateway.observability.GatewayMetricsService;
import com.gateway.llm_gateway.observability.GatewayTracing;
import com.gateway.llm_gateway.provider.ProviderException;
import com.gateway.llm_gateway.provider.ProviderException.ErrorCategory;
import com.gateway.llm_gateway.provider.ProviderRouter;
import com.gateway.llm_gateway.provider.StreamTarget;
import com.gateway.llm_gateway.ratelimit.RateLimitDecision;
import com.gateway.llm_gateway.ratelimit.RateLimitFilter;
import com.gateway.llm_gateway.ratelimit.RateLimitReservation;
import com.gateway.llm_gateway.ratelimit.RateLimiterService;
import com.gateway.llm_gateway.ratelimit.TokenEstimator;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Primary entry point for all chat completion requests (/v1/chat/completions).
 *
 * Phase 4 updates:
 * - Reconciles pre-flight TPM reservations against actual provider token usage
 *   (or refunds in full on errors) and records monthly token budget consumption.
 * - Captures streaming token usage (from upstream final chunks or character estimates)
 *   for both TPM reconciliation and AsyncUsageLogger.
 */
@RestController
@RequestMapping("/v1/chat")
@Slf4j
public class ChatCompletionController {

    private final ProviderRouter providerRouter;
    private final AsyncUsageLogger asyncUsageLogger;
    private final RateLimiterService rateLimiterService;
    private final TokenEstimator tokenEstimator;
    private final SemanticCacheService semanticCacheService;
    private final GatewayMetricsService metricsService;
    private final GatewayTracing gatewayTracing;
    private final IdempotencyService idempotencyService;

    public ChatCompletionController(ProviderRouter providerRouter,
                                    AsyncUsageLogger asyncUsageLogger,
                                    RateLimiterService rateLimiterService,
                                    TokenEstimator tokenEstimator,
                                    SemanticCacheService semanticCacheService) {
        this(providerRouter, asyncUsageLogger, rateLimiterService, tokenEstimator,
                semanticCacheService, GatewayMetricsService.noop(), GatewayTracing.noop(),
                IdempotencyService.noop());
    }

    public ChatCompletionController(ProviderRouter providerRouter,
                                    AsyncUsageLogger asyncUsageLogger,
                                    RateLimiterService rateLimiterService,
                                    TokenEstimator tokenEstimator,
                                    SemanticCacheService semanticCacheService,
                                    GatewayMetricsService metricsService,
                                    GatewayTracing gatewayTracing) {
        this(providerRouter, asyncUsageLogger, rateLimiterService, tokenEstimator,
                semanticCacheService, metricsService, gatewayTracing, IdempotencyService.noop());
    }

    @Autowired
    public ChatCompletionController(ProviderRouter providerRouter,
                                    AsyncUsageLogger asyncUsageLogger,
                                    RateLimiterService rateLimiterService,
                                    TokenEstimator tokenEstimator,
                                    SemanticCacheService semanticCacheService,
                                    GatewayMetricsService metricsService,
                                    GatewayTracing gatewayTracing,
                                    IdempotencyService idempotencyService) {
        this.providerRouter = providerRouter;
        this.asyncUsageLogger = asyncUsageLogger;
        this.rateLimiterService = rateLimiterService;
        this.tokenEstimator = tokenEstimator;
        this.semanticCacheService = semanticCacheService;
        this.metricsService = metricsService != null ? metricsService : GatewayMetricsService.noop();
        this.gatewayTracing = gatewayTracing != null ? gatewayTracing : GatewayTracing.noop();
        this.idempotencyService = idempotencyService != null ? idempotencyService : IdempotencyService.noop();
    }

    @PostMapping(
            value = "/completions",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<?> createChatCompletion(
            @Valid @RequestBody ChatCompletionRequest request,
            @RequestHeader(value = HttpHeaders.CACHE_CONTROL, required = false) String cacheControl,
            @RequestHeader(value = "X-Gateway-Routing-Strategy", required = false) String routingStrategy,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {

        Tenant tenant = TenantContext.getTenant();
        String requestId = resolveRequestId(httpRequest);
        RateLimitDecision decision = (RateLimitDecision) httpRequest.getAttribute(RateLimitFilter.DECISION_ATTR);
        RateLimitReservation reservation = (RateLimitReservation) httpRequest.getAttribute(RateLimitFilter.RESERVATION_ATTR);

        if (Boolean.TRUE.equals(request.getStream())) {
            OptionalLong refundedTpm = rateLimiterService.refundAll(tenant, reservation);
            refreshRemainingTokensHeader(httpResponse, refundedTpm);
            metricsService.recordRequest("none", request.getModel(), 400, "BYPASS", 0L);
            return ResponseEntity.badRequest()
                    .header("X-Request-Id", requestId)
                    .body(Map.of("error", Map.of(
                            "message", "For streaming, set Accept: text/event-stream header",
                            "type", "invalid_request",
                            "request_id", requestId
                    )));
        }

        long startMs = System.currentTimeMillis();

        ClaimResult claim;
        try {
            claim = idempotencyService.begin(tenant, idempotencyKey, request);
        } catch (IllegalArgumentException e) {
            OptionalLong refundedTpm = rateLimiterService.refundAll(tenant, reservation);
            refreshRemainingTokensHeader(httpResponse, refundedTpm);
            return buildSimpleErrorResponse(400, "invalid_request", e.getMessage(), requestId, httpResponse, null);
        }

        if (claim.status() == IdempotencyService.Status.MISMATCH) {
            OptionalLong refundedTpm = rateLimiterService.refundAll(tenant, reservation);
            refreshRemainingTokensHeader(httpResponse, refundedTpm);
            return buildSimpleErrorResponse(
                    422,
                    "idempotency_key_reused",
                    "Idempotency-Key was already used with a different request payload.",
                    requestId,
                    httpResponse,
                    null
            );
        }

        if (claim.status() == IdempotencyService.Status.CONFLICT) {
            OptionalLong refundedTpm = rateLimiterService.refundAll(tenant, reservation);
            refreshRemainingTokensHeader(httpResponse, refundedTpm);
            return buildSimpleErrorResponse(
                    409,
                    "idempotency_conflict",
                    "A request with this Idempotency-Key is currently in progress. Retry shortly.",
                    requestId,
                    httpResponse,
                    1
            );
        }

        if (claim.status() == IdempotencyService.Status.REPLAY) {
            IdempotencyService.StoredRecord stored = claim.replayedRecord();
            int latencyMs = (int) (System.currentTimeMillis() - startMs);
            OptionalLong refundedTpm = rateLimiterService.refundAll(tenant, reservation);
            refreshRemainingTokensHeader(httpResponse, refundedTpm);

            String replayCache = stored.cacheStatus() != null ? stored.cacheStatus() : "BYPASS";
            metricsService.recordRequest(stored.providerId() != null ? stored.providerId() : "cache",
                    request.getModel(), 200, replayCache, latencyMs);

            HttpHeaders headers = buildCommonHeaders(
                    requestId, stored.providerId(), stored.failovers(), tenant, replayCache, decision, httpResponse);
            headers.set("Idempotency-Key", claim.clientKey());
            headers.set("X-Idempotency-Replayed", "true");
            if (stored.similarity() != null) {
                headers.set("X-Cache-Similarity", String.format(Locale.ROOT, "%.4f", stored.similarity()));
            }
            return ResponseEntity.ok().headers(headers).body(stored.response());
        }

        CacheLookupResult cacheResult;
        try {
            cacheResult = gatewayTracing.inSpan(
                    "cache_lookup",
                    Map.of("model", metricsService.boundModel(request.getModel())),
                    () -> semanticCacheService.lookup(tenant, request, cacheControl)
            );
        } catch (RuntimeException e) {
            if (claim.status() == IdempotencyService.Status.ACQUIRED) {
                idempotencyService.release(claim.redisKey());
            }
            throw e;
        }
        if (cacheResult.isHit()) {
            int latencyMs = (int) (System.currentTimeMillis() - startMs);
            OptionalLong refundedTpm = rateLimiterService.refundAll(tenant, reservation);
            refreshRemainingTokensHeader(httpResponse, refundedTpm);

            metricsService.recordRequest("cache", request.getModel(), 200, "HIT", latencyMs);

            if (claim.status() == IdempotencyService.Status.ACQUIRED) {
                idempotencyService.complete(claim.redisKey(), claim.requestHash(),
                        cacheResult.response(), null, "HIT", cacheResult.similarity(), 0);
            }

            HttpHeaders headers = buildCommonHeaders(requestId, null, 0, tenant, "HIT", decision, httpResponse);
            if (claim.status() == IdempotencyService.Status.ACQUIRED) {
                headers.set("Idempotency-Key", claim.clientKey());
                headers.set("X-Idempotency-Replayed", "false");
            }
            if (cacheResult.similarity() != null) {
                headers.set("X-Cache-Similarity", String.format(Locale.ROOT, "%.4f", cacheResult.similarity()));
            }

            if (tenant != null) {
                asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                        tenant.getId(),
                        "cache",
                        request.getModel(),
                        200,
                        true,
                        0,
                        0,
                        0,
                        latencyMs,
                        null
                ));
            }

            return ResponseEntity.ok()
                    .headers(headers)
                    .body(cacheResult.response());
        }

        try {
            ProviderRouter.RouteResult<ChatCompletionResponse> result = providerRouter.route(request, routingStrategy);

            int latencyMs = (int) (System.currentTimeMillis() - startMs);
            ChatCompletionResponse response = result.response();
            Usage usage = response.getUsage();
            int promptTokens = usage != null ? usage.getPromptTokens() : 0;
            int completionTokens = usage != null ? usage.getCompletionTokens() : 0;
            int totalTokens = usage != null ? usage.getTotalTokens() : (promptTokens + completionTokens);

            OptionalLong reconciledTpm = rateLimiterService.reconcile(tenant, reservation, totalTokens, false);
            refreshRemainingTokensHeader(httpResponse, reconciledTpm);

            String cacheStatus = cacheResult.status().name();
            metricsService.recordRequest(result.providerId(), request.getModel(), 200, cacheStatus, latencyMs);
            metricsService.recordTokenUsage(result.providerId(), request.getModel(), promptTokens, completionTokens);

            if (claim.status() == IdempotencyService.Status.ACQUIRED) {
                idempotencyService.complete(claim.redisKey(), claim.requestHash(),
                        response, result.providerId(), cacheStatus, null, result.failovers());
            }

            HttpHeaders headers = buildCommonHeaders(requestId, result.providerId(),
                    result.failovers(), tenant, cacheStatus, decision, httpResponse);
            if (claim.status() == IdempotencyService.Status.ACQUIRED) {
                headers.set("Idempotency-Key", claim.clientKey());
                headers.set("X-Idempotency-Replayed", "false");
            }
            if (routingStrategy != null && !routingStrategy.isBlank()) {
                headers.set("X-Gateway-Routing-Strategy", routingStrategy.trim().toLowerCase(Locale.ROOT));
            }

            if (cacheResult.status() == CacheLookupResult.CacheStatus.MISS) {
                gatewayTracing.inSpan("cache_write",
                        Map.of("model", metricsService.boundModel(request.getModel())),
                        () -> semanticCacheService.putAsync(tenant, request, cacheResult, response));
            }

            if (tenant != null) {
                asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                        tenant.getId(),
                        result.providerId(),
                        request.getModel(),
                        200,
                        false,
                        result.failovers(),
                        promptTokens,
                        completionTokens,
                        latencyMs,
                        null
                ));
            }

            return ResponseEntity.ok()
                    .headers(headers)
                    .body(response);

        } catch (ProviderException e) {
            if (claim.status() == IdempotencyService.Status.ACQUIRED) {
                idempotencyService.release(claim.redisKey());
            }
            int latencyMs = (int) (System.currentTimeMillis() - startMs);
            log.error("Request {} failed for tenant {}: {}", requestId, tenantName(tenant), e.getMessage());

            OptionalLong refundedTpm = rateLimiterService.refundAll(tenant, reservation);
            refreshRemainingTokensHeader(httpResponse, refundedTpm);

            ResponseEntity<Map<String, Object>> errorResponse = buildProviderErrorResponse(requestId, e, httpResponse);
            metricsService.recordRequest(e.getProviderName(), request.getModel(),
                    errorResponse.getStatusCode().value(), cacheResult.status().name(), latencyMs);

            if (tenant != null) {
                asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                        tenant.getId(), e.getProviderName(), request.getModel(),
                        e.getStatusCode(), false, 0, 0, 0, latencyMs, e.getCategory().name()
                ));
            }

            return errorResponse;
        } catch (RuntimeException e) {
            if (claim.status() == IdempotencyService.Status.ACQUIRED) {
                idempotencyService.release(claim.redisKey());
            }
            throw e;
        }
    }

    @PostMapping(
            value = "/completions",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE
    )
    public SseEmitter createStreamingChatCompletion(
            @Valid @RequestBody ChatCompletionRequest request,
            HttpServletRequest httpRequest) {

        request.setStream(true);

        Tenant tenant = TenantContext.getTenant();
        String requestId = resolveRequestId(httpRequest);
        RateLimitReservation reservation = (RateLimitReservation) httpRequest.getAttribute(RateLimitFilter.RESERVATION_ATTR);
        long startMs = System.currentTimeMillis();

        SseEmitter emitter = new SseEmitter(120_000L);
        StreamTarget target = new StreamTarget(emitter);

        emitter.onCompletion(() -> {
            target.markClientDisconnected();
            int latencyMs = (int) (System.currentTimeMillis() - startMs);
            log.info("SSE stream completed for tenant {} in {}ms", tenantName(tenant), latencyMs);
        });

        emitter.onTimeout(() -> {
            target.markClientDisconnected();
            log.warn("SSE stream timed out for tenant {}", tenantName(tenant));
            emitter.complete();
        });

        emitter.onError(ex -> {
            target.markClientDisconnected();
            log.error("SSE stream error for tenant {}: {}", tenantName(tenant), ex.getMessage());
        });

        try {
            ProviderRouter.RouteResult<Void> result = providerRouter.routeStream(request, target);
            int latencyMs = (int) (System.currentTimeMillis() - startMs);

            Usage streamUsage = resolveStreamUsage(request, target);
            rateLimiterService.reconcile(tenant, reservation, streamUsage.getTotalTokens(), false);
            metricsService.recordRequest(result.providerId(), request.getModel(), 200, "BYPASS", latencyMs);
            metricsService.recordTokenUsage(result.providerId(), request.getModel(),
                    streamUsage.getPromptTokens(), streamUsage.getCompletionTokens());

            if (tenant != null) {
                asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                        tenant.getId(),
                        result.providerId(),
                        request.getModel(),
                        200,
                        false,
                        result.failovers(),
                        streamUsage.getPromptTokens(),
                        streamUsage.getCompletionTokens(),
                        latencyMs,
                        null
                ));
            }
        } catch (ProviderException e) {
            int latencyMs = (int) (System.currentTimeMillis() - startMs);
            rateLimiterService.refundAll(tenant, reservation);
            int httpStatus = e.getCategory() == ErrorCategory.BAD_REQUEST
                    ? 400
                    : (e.getStatusCode() >= 500 ? 503 : e.getStatusCode());
            metricsService.recordRequest(e.getProviderName(), request.getModel(), httpStatus, "BYPASS", latencyMs);
            if (tenant != null) {
                asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                        tenant.getId(), e.getProviderName(), request.getModel(),
                        e.getStatusCode(), false, 0, 0, 0, latencyMs, e.getCategory().name()
                ));
            }
            target.failMidStream(e.getMessage());
        }

        return emitter;
    }

    private Usage resolveStreamUsage(ChatCompletionRequest request, StreamTarget target) {
        Usage reported = target.getReportedUsage();
        if (reported != null && reported.getTotalTokens() > 0) {
            return reported;
        }
        if (target.getOutputChars() <= 0) {
            return Usage.builder().promptTokens(0).completionTokens(0).totalTokens(0).build();
        }
        int promptTokens = tokenEstimator.estimatePromptTokens(request);
        int completionTokens = tokenEstimator.estimateCompletionTokensFromChars(target.getOutputChars());
        return Usage.builder()
                .promptTokens(promptTokens)
                .completionTokens(completionTokens)
                .totalTokens(promptTokens + completionTokens)
                .build();
    }

    private ResponseEntity<Map<String, Object>> buildSimpleErrorResponse(int status,
                                                                         String type,
                                                                         String message,
                                                                         String requestId,
                                                                         HttpServletResponse httpResponse,
                                                                         Integer retryAfterSeconds) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (httpResponse == null || httpResponse.getHeader("X-Request-Id") == null) {
            builder.header("X-Request-Id", requestId);
        }
        if (retryAfterSeconds != null) {
            builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
        }
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("type", type);
        error.put("message", message);
        error.put("request_id", requestId);
        return builder.body(Map.of("error", error));
    }

    private ResponseEntity<Map<String, Object>> buildProviderErrorResponse(String requestId,
                                                                           ProviderException e,
                                                                           HttpServletResponse httpResponse) {
        int httpStatus = e.getCategory() == ErrorCategory.BAD_REQUEST
                ? 400
                : (e.getStatusCode() >= 500 ? 503 : e.getStatusCode());

        String errorType = e.getCategory() == ErrorCategory.BAD_REQUEST
                ? "invalid_request"
                : (e.getCategory() == ErrorCategory.TIMEOUT ? "upstream_timeout" : "provider_unavailable");

        Map<String, Object> errorBody = new LinkedHashMap<>();
        errorBody.put("type", errorType);
        errorBody.put("message", e.getMessage());
        errorBody.put("request_id", requestId);
        if (e.getRetryAfterSeconds() != null) {
            errorBody.put("retry_after_seconds", e.getRetryAfterSeconds());
        }

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(httpStatus);
        if (httpResponse == null || httpResponse.getHeader("X-Request-Id") == null) {
            builder.header("X-Request-Id", requestId);
        }
        if (e.getRetryAfterSeconds() != null) {
            builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(e.getRetryAfterSeconds()));
        }
        return builder.body(Map.of("error", errorBody));
    }

    private HttpHeaders buildCommonHeaders(String requestId,
                                           String providerId,
                                           int failovers,
                                           Tenant tenant,
                                           String cacheStatus,
                                           RateLimitDecision decision,
                                           HttpServletResponse httpResponse) {
        HttpHeaders headers = new HttpHeaders();
        if (httpResponse == null || httpResponse.getHeader("X-Request-Id") == null) {
            headers.set("X-Request-Id", requestId);
        }
        headers.set("X-Cache", cacheStatus);
        if (providerId != null) {
            headers.set("X-Gateway-Provider", providerId);
        }
        headers.set("X-Gateway-Failovers", String.valueOf(failovers));
        if (decision == null && tenant != null) {
            headers.set("X-RateLimit-Limit-Requests", String.valueOf(tenant.getRpmLimit()));
            headers.set("X-RateLimit-Limit-Tokens", String.valueOf(tenant.getTpmLimit()));
        }
        return headers;
    }

    private void refreshRemainingTokensHeader(HttpServletResponse httpResponse, OptionalLong updatedTpm) {
        if (httpResponse != null && updatedTpm.isPresent() && !httpResponse.isCommitted()) {
            httpResponse.setHeader("X-RateLimit-Remaining-Tokens", String.valueOf(updatedTpm.getAsLong()));
        }
    }

    private String resolveRequestId(HttpServletRequest httpRequest) {
        Object attr = httpRequest != null ? httpRequest.getAttribute(RateLimitFilter.REQUEST_ID_ATTR) : null;
        if (attr instanceof String id && !id.isBlank()) {
            return id;
        }
        return "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private String tenantName(Tenant tenant) {
        return tenant != null ? tenant.getName() : "anonymous";
    }
}
