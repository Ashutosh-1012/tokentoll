package com.gateway.llm_gateway.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.ratelimit.RateLimitFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Map;

/**
 * Separates the operator/admin plane (/admin/**) from the tenant data plane (/v1/**).
 *
 * SECURITY NOTES:
 * - Tenant API keys (lgk_live_...) are NEVER accepted on /admin/** routes.
 * - Compares tokens using MessageDigest.isEqual (constant-time) to avoid timing side-channels.
 */
@Component
public class AdminTokenAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final GatewayProperties gatewayProperties;
    private final ObjectMapper objectMapper;

    public AdminTokenAuthenticationFilter(GatewayProperties gatewayProperties) {
        this(gatewayProperties, new ObjectMapper());
    }

    @Autowired
    public AdminTokenAuthenticationFilter(GatewayProperties gatewayProperties, ObjectMapper objectMapper) {
        this.gatewayProperties = gatewayProperties;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/admin");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            sendUnauthorized(request, response, "Missing admin bearer token.");
            return;
        }

        String provided = authHeader.substring(BEARER_PREFIX.length()).trim();
        String expected = gatewayProperties.getAdmin().getToken();

        if (expected == null || expected.isBlank() || !constantTimeEquals(provided, expected)) {
            sendUnauthorized(request, response, "Invalid admin token.");
            return;
        }

        try {
            UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                    "admin",
                    null,
                    Collections.singletonList(new SimpleGrantedAuthority("ROLE_ADMIN"))
            );
            SecurityContextHolder.getContext().setAuthentication(auth);
            filterChain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8)
        );
    }

    private void sendUnauthorized(HttpServletRequest request, HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        Object reqId = request.getAttribute(RateLimitFilter.REQUEST_ID_ATTR);
        Map<String, Object> error = reqId instanceof String s && !s.isBlank()
                ? Map.of("type", "authentication_error", "message", message, "request_id", s)
                : Map.of("type", "authentication_error", "message", message);
        objectMapper.writeValue(response.getOutputStream(), Map.of("error", error));
    }
}
