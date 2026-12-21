package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.auth.TenantContext;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.Usage;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.logging.AsyncUsageLogger;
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
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;

@RestController
@RequestMapping("/v1/chat")
@RequiredArgsConstructor
@Slf4j
public class ChatCompletionController {

    private final ProviderRouter providerRouter;
    private final AsyncUsageLogger asyncUsageLogger;
    private final RateLimiterService rateLimiterService;
    private final TokenEstimator tokenEstimator;

    @PostMapping(
            value = "/completions",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<?> createChatCompletion(
            @Valid @RequestBody ChatCompletionRequest request,
            HttpServletRequest httpRequest) {

        if (Boolean.TRUE.equals(request.getStream())) {
            return ResponseEntity.badRequest().body(Map.of("error", Map.of(
                    "message", "For streaming, set Accept: text/event-stream header",
                    "type", "invalid_request"
            )));
        }

        Tenant tenant = TenantContext.getTenant();
        String requestId = resolveRequestId(httpRequest);
        RateLimitReservation reservation = (RateLimitReservation) httpRequest.getAttribute(RateLimitFilter.RESERVATION_ATTR);
        RateLimitDecision decision = (RateLimitDecision) httpRequest.getAttribute(RateLimitFilter.DECISION_ATTR);
        long startMs = System.currentTimeMillis();

        try {
            ProviderRouter.RouteResult<ChatCompletionResponse> result = providerRouter.route(request);

            int latencyMs = (int) (System.currentTimeMillis() - startMs);
            ChatCompletionResponse response = result.response();
            int totalTokens = response.getUsage() != null ? response.getUsage().getTotalTokens() : 0;

            OptionalLong updatedTpm = rateLimiterService.reconcile(tenant, reservation, totalTokens, false);
            HttpHeaders headers = buildCommonHeaders(requestId, result.providerId(),
                    result.failovers(), tenant, "MISS", decision, updatedTpm);

            if (tenant != null) {
                asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                        tenant.getId(),
                        result.providerId(),
                        request.getModel(),
                        200,
                        false,
                        result.failovers(),
                        response.getUsage() != null ? response.getUsage().getPromptTokens() : 0,
                        response.getUsage() != null ? response.getUsage().getCompletionTokens() : 0,
                        latencyMs,
                        null
                ));
            }

            return ResponseEntity.ok()
                    .headers(headers)
                    .body(response);

        } catch (ProviderException e) {
            rateLimiterService.refundAll(tenant, reservation);
            int latencyMs = (int) (System.currentTimeMillis() - startMs);
            log.error("Request {} failed for tenant {}: {}", requestId, tenantName(tenant), e.getMessage());

            if (tenant != null) {
                asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                        tenant.getId(), e.getProviderName(), request.getModel(),
                        e.getStatusCode(), false, 0, 0, 0, latencyMs, e.getCategory().name()
                ));
            }

            return buildProviderErrorResponse(requestId, e);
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
            log.info("SSE stream completed for tenant {} in {}ms", tenantName(tenant), System.currentTimeMillis() - startMs);
        });
        emitter.onTimeout(() -> {
            target.markClientDisconnected();
            emitter.complete();
        });
        emitter.onError(ex -> target.markClientDisconnected());

        try {
            ProviderRouter.RouteResult<Void> result = providerRouter.routeStream(request, target);
            int latencyMs = (int) (System.currentTimeMillis() - startMs);

            Usage reported = target.getReportedUsage();
            int promptTokens = reported != null ? reported.getPromptTokens() : tokenEstimator.estimatePromptTokens(request);
            int completionTokens = reported != null
                    ? reported.getCompletionTokens()
                    : tokenEstimator.estimateCompletionTokensFromChars(target.getOutputChars());
            int totalTokens = promptTokens + completionTokens;

            rateLimiterService.reconcile(tenant, reservation, totalTokens, false);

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
        } catch (ProviderException e) {
            rateLimiterService.refundAll(tenant, reservation);
            int latencyMs = (int) (System.currentTimeMillis() - startMs);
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

    private ResponseEntity<Map<String, Object>> buildProviderErrorResponse(String requestId, ProviderException e) {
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

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(httpStatus)
                .header("X-Request-Id", requestId);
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
                                           OptionalLong updatedTpm) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Request-Id", requestId);
        headers.set("X-Cache", cacheStatus);
        headers.set("X-Gateway-Provider", providerId);
        headers.set("X-Gateway-Failovers", String.valueOf(failovers));
        if (decision != null) {
            headers.set("X-RateLimit-Limit-Requests", String.valueOf(decision.rpmLimit()));
            headers.set("X-RateLimit-Remaining-Requests", String.valueOf(decision.rpmRemaining()));
            headers.set("X-RateLimit-Limit-Tokens", String.valueOf(decision.tpmLimit()));
            long tpmRem = updatedTpm.isPresent() ? updatedTpm.getAsLong() : decision.tpmRemaining();
            headers.set("X-RateLimit-Remaining-Tokens", String.valueOf(tpmRem));
        } else if (tenant != null) {
            headers.set("X-RateLimit-Limit-Requests", String.valueOf(tenant.getRpmLimit()));
            headers.set("X-RateLimit-Limit-Tokens", String.valueOf(tenant.getTpmLimit()));
        }
        return headers;
    }

    private String resolveRequestId(HttpServletRequest request) {
        Object attr = request.getAttribute(RateLimitFilter.REQUEST_ID_ATTR);
        if (attr instanceof String id && !id.isBlank()) {
            return id;
        }
        return "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private String tenantName(Tenant tenant) {
        return tenant != null ? tenant.getName() : "anonymous";
    }
}