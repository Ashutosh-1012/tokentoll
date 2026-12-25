package com.gateway.llm_gateway.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.observability.GatewayTracing;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;

@Component
@Slf4j
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";
    private final ApiKeyService apiKeyService;
    private final GatewayTracing gatewayTracing;
    private final FailedAuthRateLimiter failedAuthRateLimiter;
    private final ObjectMapper objectMapper;

    public ApiKeyAuthenticationFilter(ApiKeyService apiKeyService) {
        this(apiKeyService, GatewayTracing.noop(), null, new ObjectMapper());
    }

    public ApiKeyAuthenticationFilter(ApiKeyService apiKeyService, GatewayTracing gatewayTracing) {
        this(apiKeyService, gatewayTracing, null, new ObjectMapper());
    }

    public ApiKeyAuthenticationFilter(ApiKeyService apiKeyService,
                                      GatewayTracing gatewayTracing,
                                      FailedAuthRateLimiter failedAuthRateLimiter) {
        this(apiKeyService, gatewayTracing, failedAuthRateLimiter, new ObjectMapper());
    }

    @Autowired
    public ApiKeyAuthenticationFilter(ApiKeyService apiKeyService,
                                      GatewayTracing gatewayTracing,
                                      FailedAuthRateLimiter failedAuthRateLimiter,
                                      ObjectMapper objectMapper) {
        this.apiKeyService = apiKeyService;
        this.gatewayTracing = gatewayTracing != null ? gatewayTracing : GatewayTracing.noop();
        this.failedAuthRateLimiter = failedAuthRateLimiter;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        // Public endpoints, Swagger UI (non-prod), and /admin/** (handled by AdminTokenAuthenticationFilter)
        return path.startsWith("/actuator")
                || path.startsWith("/admin")
                || path.startsWith("/swagger-ui")
                || path.startsWith("/v3/api-docs")
                || path.equals("/openapi.yaml")
                || path.equals("/error");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String clientIp = request.getRemoteAddr();
        if (failedAuthRateLimiter != null && failedAuthRateLimiter.isBlocked(clientIp)) {
            response.setHeader(HttpHeaders.RETRY_AFTER, "60");
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            objectMapper.writeValue(response.getOutputStream(), Map.of(
                    "error", Map.of(
                            "type", "rate_limit_exceeded",
                            "message", "Too many failed authentication attempts. Retry after 60 seconds."
                    )
            ));
            return;
        }

        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);

        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            if (failedAuthRateLimiter != null) {
                failedAuthRateLimiter.recordFailure(clientIp);
            }
            sendUnauthorized(response, "Missing or malformed Authorization header. Expected 'Bearer <key>'");
            return;
        }

        String rawKey = authHeader.substring(BEARER_PREFIX.length()).trim();
        Optional<Tenant> tenantOpt = gatewayTracing.inSpan(
                "auth", Map.of(), () -> apiKeyService.authenticate(rawKey));

        if (tenantOpt.isEmpty()) {
            if (failedAuthRateLimiter != null) {
                failedAuthRateLimiter.recordFailure(clientIp);
            }
            sendUnauthorized(response, "Invalid or inactive API key.");
            return;
        }

        Tenant tenant = tenantOpt.get();

        try {
            TenantContext.setTenant(tenant);
            MDC.put("tenant", tenant.getName());

            UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                    tenant.getName(),
                    null,
                    Collections.singletonList(new SimpleGrantedAuthority("ROLE_TENANT"))
            );
            SecurityContextHolder.getContext().setAuthentication(authentication);

            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
            MDC.remove("tenant");
            SecurityContextHolder.clearContext();
        }
    }

    private void sendUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);

        Map<String, Object> errorPayload = Map.of(
                "error", Map.of(
                        "message", message,
                        "type", "invalid_request_error",
                        "code", "invalid_api_key"
                )
        );

        objectMapper.writeValue(response.getOutputStream(), errorPayload);
    }
}
