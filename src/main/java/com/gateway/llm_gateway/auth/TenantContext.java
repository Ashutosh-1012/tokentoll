package com.gateway.llm_gateway.auth;

import com.gateway.llm_gateway.entity.Tenant;

/**
 * Thread-safe holder for the authenticated tenant context.
 * Uses ThreadLocal, safe with Java 21 Virtual Threads as long as clear() is called in a finally block.
 */
public final class TenantContext {

    private static final ThreadLocal<Tenant> CURRENT_TENANT = new ThreadLocal<>();

    private TenantContext() {
    }

    public static void setTenant(Tenant tenant) {
        CURRENT_TENANT.set(tenant);
    }

    public static Tenant getTenant() {
        return CURRENT_TENANT.get();
    }

    public static void clear() {
        CURRENT_TENANT.remove();
    }
}
