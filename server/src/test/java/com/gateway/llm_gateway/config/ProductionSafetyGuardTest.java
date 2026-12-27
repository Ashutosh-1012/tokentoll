package com.gateway.llm_gateway.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductionSafetyGuardTest {

    @Test
    void rejectsDefaultDevAdminTokenInProd() {
        GatewayProperties props = new GatewayProperties();
        props.getAdmin().setToken("lgk_admin_dev_token");

        ProductionSafetyGuard guard = new ProductionSafetyGuard(props, false, false);

        assertThatThrownBy(guard::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("gateway.admin.token");
    }

    @Test
    void rejectsBlankOrShortAdminTokenInProd() {
        GatewayProperties blank = new GatewayProperties();
        blank.getAdmin().setToken("   ");
        assertThatThrownBy(() -> new ProductionSafetyGuard(blank, false, false).validate())
                .isInstanceOf(IllegalStateException.class);

        GatewayProperties shortToken = new GatewayProperties();
        shortToken.getAdmin().setToken("too-short-token");
        assertThatThrownBy(() -> new ProductionSafetyGuard(shortToken, false, false).validate())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsEnabledSwaggerOrApiDocsInProd() {
        GatewayProperties props = new GatewayProperties();
        props.getAdmin().setToken("prod_super_secure_admin_token_123456");

        assertThatThrownBy(() -> new ProductionSafetyGuard(props, true, false).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Swagger UI");

        assertThatThrownBy(() -> new ProductionSafetyGuard(props, false, true).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Swagger UI");
    }

    @Test
    void passesWithStrongTokenAndDocsDisabled() {
        GatewayProperties props = new GatewayProperties();
        props.getAdmin().setToken("prod_super_secure_admin_token_123456");

        assertThatCode(() -> new ProductionSafetyGuard(props, false, false).validate())
                .doesNotThrowAnyException();
    }
}
