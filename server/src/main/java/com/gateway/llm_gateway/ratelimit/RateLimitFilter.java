package com.gateway.llm_gateway.ratelimit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.auth.TenantContext;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.observability.GatewayTracing;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Enforces request size limits, schema validation, and per-tenant RPM/TPM/budget
 * rate limits on the tenant data plane (/v1/**), running after ApiKeyAuthenticationFilter
 * and before ChatCompletionController / ProviderRouter.
 *
 * Pipeline order (component-design.md Section 1):
 *   RequestId -> SizeLimit -> Auth -> Validate -> RateLimit -> Cache -> Router
 */
@Component
@Slf4j
public class RateLimitFilter extends OncePerRequestFilter {

    public static final String REQUEST_ID_ATTR = "gateway.requestId";
    public static final String RESERVATION_ATTR = "gateway.rateLimitReservation";
    public static final String DECISION_ATTR = "gateway.rateLimitDecision";

    private static final String HEADER_REQUEST_ID = "X-Request-Id";
    private static final String HEADER_LIMIT_REQUESTS = "X-RateLimit-Limit-Requests";
    private static final String HEADER_REMAINING_REQUESTS = "X-RateLimit-Remaining-Requests";
    private static final String HEADER_LIMIT_TOKENS = "X-RateLimit-Limit-Tokens";
    private static final String HEADER_REMAINING_TOKENS = "X-RateLimit-Remaining-Tokens";
    private static final String HEADER_RATE_LIMIT_MODE = "X-RateLimit-Mode";

    private final RateLimiterService rateLimiterService;
    private final TokenEstimator tokenEstimator;
    private final GatewayProperties gatewayProperties;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final GatewayTracing gatewayTracing;

    public RateLimitFilter(RateLimiterService rateLimiterService,
                           TokenEstimator tokenEstimator,
                           GatewayProperties gatewayProperties,
                           ObjectMapper objectMapper,
                           Validator validator) {
        this(rateLimiterService, tokenEstimator, gatewayProperties, objectMapper, validator, GatewayTracing.noop());
    }

    @Autowired
    public RateLimitFilter(RateLimiterService rateLimiterService,
                           TokenEstimator tokenEstimator,
                           GatewayProperties gatewayProperties,
                           ObjectMapper objectMapper,
                           Validator validator,
                           GatewayTracing gatewayTracing) {
        this.rateLimiterService = rateLimiterService;
        this.tokenEstimator = tokenEstimator;
        this.gatewayProperties = gatewayProperties;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.gatewayTracing = gatewayTracing != null ? gatewayTracing : GatewayTracing.noop();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/actuator")
                || path.startsWith("/admin")
                || path.startsWith("/swagger-ui")
                || path.startsWith("/v3/api-docs")
                || path.equals("/v1/models")
                || path.equals("/openapi.yaml")
                || path.equals("/error");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String requestId = resolveOrCreateRequestId(request);
        request.setAttribute(REQUEST_ID_ATTR, requestId);
        response.setHeader(HEADER_REQUEST_ID, requestId);

        Tenant tenant = TenantContext.getTenant();
        if (tenant == null || !gatewayProperties.getRateLimit().isEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }

        // 1. Bounded repeatable-read body wrapper (413 Payload Too Large guard)
        CachedBodyHttpServletRequest wrappedRequest;
        try {
            int maxBytes = Math.max(1024, gatewayProperties.getRateLimit().getMaxRequestBytes());
            wrappedRequest = new CachedBodyHttpServletRequest(request, maxBytes);
        } catch (CachedBodyHttpServletRequest.PayloadTooLargeException ex) {
            writeErrorResponse(response, HttpStatus.PAYLOAD_TOO_LARGE, "payload_too_large",
                    "request_too_large", ex.getMessage(), requestId, null);
            return;
        }

        // 2. Validate payload before rate limiting so malformed requests don't consume TPM
        long estimatedTokens = 1L;
        if ("POST".equalsIgnoreCase(wrappedRequest.getMethod())
                && wrappedRequest.getRequestURI().startsWith("/v1/chat/completions")) {
            byte[] body = wrappedRequest.getCachedBody();
            if (body.length == 0) {
                writeErrorResponse(response, HttpStatus.BAD_REQUEST, "invalid_request",
                        "empty_body", "Request body must not be empty", requestId, null);
                return;
            }

            ChatCompletionRequest chatRequest;
            try {
                chatRequest = objectMapper.readValue(body, ChatCompletionRequest.class);
            } catch (JsonProcessingException ex) {
                writeErrorResponse(response, HttpStatus.BAD_REQUEST, "invalid_request",
                        "malformed_json", "Malformed JSON request body", requestId, null);
                return;
            }

            Set<ConstraintViolation<ChatCompletionRequest>> violations = validator.validate(chatRequest);
            if (!violations.isEmpty()) {
                String msg = violations.stream()
                        .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                        .sorted()
                        .collect(Collectors.joining("; "));
                writeErrorResponse(response, HttpStatus.BAD_REQUEST, "invalid_request",
                        "validation_error", msg, requestId, null);
                return;
            }

            estimatedTokens = tokenEstimator.estimateReservationTokens(chatRequest, tenant);
        } else if (wrappedRequest.getCachedBody().length > 0) {
            estimatedTokens = Math.max(1L, wrappedRequest.getCachedBody().length / 4L);
        }

        // 3. Atomic RPM + TPM + Monthly Budget check
        long tokensToReserve = estimatedTokens;
        RateLimitDecision decision = gatewayTracing.inSpan(
                "rate_limit",
                Map.of("estimated_tokens", String.valueOf(tokensToReserve)),
                () -> rateLimiterService.checkAndReserve(tenant, tokensToReserve)
        );
        if (!decision.allowed()) {
            writeRateLimitHeaders(response, decision);
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));

            String errorType = decision.limitType() == RateLimitDecision.LimitType.MONTHLY_BUDGET
                    ? "quota_exceeded"
                    : "rate_limit_exceeded";
            String subCode = switch (decision.limitType()) {
                case RPM -> "rpm_limit_exceeded";
                case TPM -> "tpm_limit_exceeded";
                case MONTHLY_BUDGET -> "monthly_budget_exceeded";
                case NONE -> "rate_limit_exceeded";
            };
            writeErrorResponse(response, HttpStatus.TOO_MANY_REQUESTS, errorType,
                    subCode, decision.detailMessage(), requestId, decision.retryAfterSeconds());
            return;
        }

        // 4. Attach reservation & initial rate-limit headers (including for SSE streaming)
        RateLimitReservation reservation = decision.reservation();
        wrappedRequest.setAttribute(DECISION_ATTR, decision);
        wrappedRequest.setAttribute(RESERVATION_ATTR, reservation);
        writeRateLimitHeaders(response, decision);

        try {
            filterChain.doFilter(wrappedRequest, response);
        } finally {
            // Safety net: if controller/handler exited abnormally without reconciling, refund full reservation
            if (reservation != null && !reservation.isReconciled()) {
                rateLimiterService.refundAll(tenant, reservation);
            }
        }
    }

    private void writeRateLimitHeaders(HttpServletResponse response, RateLimitDecision decision) {
        response.setHeader(HEADER_LIMIT_REQUESTS, String.valueOf(decision.rpmLimit()));
        response.setHeader(HEADER_REMAINING_REQUESTS, String.valueOf(decision.rpmRemaining()));
        response.setHeader(HEADER_LIMIT_TOKENS, String.valueOf(decision.tpmLimit()));
        response.setHeader(HEADER_REMAINING_TOKENS, String.valueOf(decision.tpmRemaining()));
        if (decision.fallbackUsed()) {
            response.setHeader(HEADER_RATE_LIMIT_MODE, "fallback");
        }
    }

    private void writeErrorResponse(HttpServletResponse response,
                                    HttpStatus status,
                                    String type,
                                    String code,
                                    String message,
                                    String requestId,
                                    Long retryAfterSeconds) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);

        Map<String, Object> error = new LinkedHashMap<>();
        error.put("type", type);
        error.put("message", message);
        error.put("code", code);
        error.put("request_id", requestId);
        if (retryAfterSeconds != null) {
            error.put("retry_after_seconds", retryAfterSeconds);
        }

        objectMapper.writeValue(response.getOutputStream(), Map.of("error", error));
    }

    private String resolveOrCreateRequestId(HttpServletRequest request) {
        Object attr = request.getAttribute(REQUEST_ID_ATTR);
        if (attr instanceof String existing && !existing.isBlank()) {
            return existing;
        }
        String incoming = request.getHeader(HEADER_REQUEST_ID);
        if (incoming != null && !incoming.isBlank() && incoming.length() <= 64) {
            return incoming.trim();
        }
        return "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
