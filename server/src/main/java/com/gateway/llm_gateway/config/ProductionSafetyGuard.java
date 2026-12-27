package com.gateway.llm_gateway.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Fail-fast startup validation active only under the "prod" Spring profile.
 * Prevents accidentally deploying with default dev credentials or publicly
 * exposed API docs/mock endpoints.
 */
@Component
@Profile("prod")
@Slf4j
public class ProductionSafetyGuard implements InitializingBean {

    private static final int MIN_ADMIN_TOKEN_LENGTH = 24;
    private static final Set<String> FORBIDDEN_TOKENS = Set.of(
            "lgk_admin_dev_token",
            "changeme",
            "admin",
            "secret",
            "dev-admin-token"
    );

    private final GatewayProperties gatewayProperties;
    private final boolean swaggerUiEnabled;
    private final boolean apiDocsEnabled;

    public ProductionSafetyGuard(
            GatewayProperties gatewayProperties,
            @Value("${springdoc.swagger-ui.enabled:false}") boolean swaggerUiEnabled,
            @Value("${springdoc.api-docs.enabled:false}") boolean apiDocsEnabled) {
        this.gatewayProperties = gatewayProperties;
        this.swaggerUiEnabled = swaggerUiEnabled;
        this.apiDocsEnabled = apiDocsEnabled;
    }

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    void validate() {
        String adminToken = gatewayProperties.getAdmin() != null
                ? gatewayProperties.getAdmin().getToken()
                : null;

        if (adminToken == null || adminToken.isBlank()) {
            throw new IllegalStateException(
                    "Production startup aborted: ADMIN_TOKEN (gateway.admin.token) must be set.");
        }
        String normalized = adminToken.trim();
        if (FORBIDDEN_TOKENS.contains(normalized.toLowerCase()) || normalized.length() < MIN_ADMIN_TOKEN_LENGTH) {
            throw new IllegalStateException(
                    "Production startup aborted: gateway.admin.token must not be a dev/default value "
                            + "and must be at least " + MIN_ADMIN_TOKEN_LENGTH + " characters long.");
        }
        if (swaggerUiEnabled || apiDocsEnabled) {
            throw new IllegalStateException(
                    "Production startup aborted: Swagger UI and OpenAPI docs endpoints must be disabled in 'prod'.");
        }
        log.info("ProductionSafetyGuard passed: strong admin token configured and Swagger/docs disabled.");
    }
}
