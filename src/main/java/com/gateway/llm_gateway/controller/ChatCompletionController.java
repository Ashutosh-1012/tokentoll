package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.auth.TenantContext;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.logging.AsyncUsageLogger;
import com.gateway.llm_gateway.provider.ProviderException;
import com.gateway.llm_gateway.provider.ProviderException.ErrorCategory;
import com.gateway.llm_gateway.provider.ProviderRouter;
import com.gateway.llm_gateway.provider.StreamTarget;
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
import java.util.UUID;

/**
 * Primary entry point for all chat completion requests (/v1/chat/completions).
 *
 * Phase 3 updates:
 * - Wires StreamTarget lifecycle hooks (onCompletion/onTimeout/onError) so client
 *   disconnects immediately stop upstream provider reads.
 * - Maps ProviderException categories cleanly per openapi.yaml:
 *     - BAD_REQUEST -> 400 invalid_request
 *     - all providers down -> 503 provider_unavailable with Retry-After header
 */
@RestController
@RequestMapping("/v1/chat")
@RequiredArgsConstructor
@Slf4j
public class ChatCompletionController {

    private final ProviderRouter providerRouter;
    private final AsyncUsageLogger asyncUsageLogger;

    @PostMapping(
            value = "/completions",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<?> createChatCompletion(
            @Valid @RequestBody ChatCompletionRequest request) {

        if (Boolean.TRUE.equals(request.getStream())) {
            return ResponseEntity.badRequest().body(Map.of("error", Map.of(
                    "message", "For streaming, set Accept: text/event-stream header",
                    "type", "invalid_request"
            )));
        }

        Tenant tenant = TenantContext.getTenant();
        String requestId = "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        long startMs = System.currentTimeMillis();

        try {
            ProviderRouter.RouteResult<ChatCompletionResponse> result = providerRouter.route(request);

            int latencyMs = (int) (System.currentTimeMillis() - startMs);
            ChatCompletionResponse response = result.response();

            HttpHeaders headers = buildCommonHeaders(requestId, result.providerId(),
                    result.failovers(), tenant, "MISS");

            if (tenant != null) {
                asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                        tenant.getId(),
                        result.providerId(),
                        request.getModel(),
                        200,
                        false,
                        result.failovers(),
                        response.getUsage().getPromptTokens(),
                        response.getUsage().getCompletionTokens(),
                        latencyMs,
                        null
                ));
            }

            return ResponseEntity.ok()
                    .headers(headers)
                    .body(response);

        } catch (ProviderException e) {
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
            @Valid @RequestBody ChatCompletionRequest request) {

        request.setStream(true);

        Tenant tenant = TenantContext.getTenant();
        String requestId = "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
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

            if (tenant != null) {
                asyncUsageLogger.log(new AsyncUsageLogger.LogEntry(
                        tenant.getId(),
                        result.providerId(),
                        request.getModel(),
                        200,
                        false,
                        result.failovers(),
                        0,
                        0,
                        latencyMs,
                        null
                ));
            }
        } catch (ProviderException e) {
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

    private HttpHeaders buildCommonHeaders(String requestId, String providerId,
                                           int failovers, Tenant tenant, String cacheStatus) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Request-Id", requestId);
        headers.set("X-Cache", cacheStatus);
        headers.set("X-Gateway-Provider", providerId);
        headers.set("X-Gateway-Failovers", String.valueOf(failovers));
        if (tenant != null) {
            headers.set("X-RateLimit-Limit-Requests", String.valueOf(tenant.getRpmLimit()));
            headers.set("X-RateLimit-Limit-Tokens", String.valueOf(tenant.getTpmLimit()));
        }
        return headers;
    }

    private String tenantName(Tenant tenant) {
        return tenant != null ? tenant.getName() : "anonymous";
    }
}
