package com.gateway.llm_gateway.ratelimit;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.entity.Tenant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LocalRateLimiterFallbackTest {

    private LocalRateLimiterFallback fallback;

    @BeforeEach
    void setUp() {
        GatewayProperties properties = new GatewayProperties();
        properties.getRateLimit().setRedisFallbackScale(0.5);
        fallback = new LocalRateLimiterFallback(properties);
    }

    @Test
    @DisplayName("Applies conservative 50% scale during Redis outage and isolates tenants")
    void appliesConservativeScaleAndIsolatesTenants() {
        Tenant tenantA = Tenant.builder().id(UUID.randomUUID()).name("tenant-a").rpmLimit(4).tpmLimit(1000).build();
        Tenant tenantB = Tenant.builder().id(UUID.randomUUID()).name("tenant-b").rpmLimit(4).tpmLimit(1000).build();

        // Effective RPM = 4 * 0.5 = 2
        RateLimitDecision d1 = fallback.checkAndReserve(tenantA, 100);
        RateLimitDecision d2 = fallback.checkAndReserve(tenantA, 100);
        RateLimitDecision d3 = fallback.checkAndReserve(tenantA, 100);

        assertTrue(d1.allowed());
        assertTrue(d1.fallbackUsed());
        assertEquals(2, d1.rpmLimit());
        assertTrue(d2.allowed());
        assertFalse(d3.allowed());
        assertEquals(RateLimitDecision.LimitType.RPM, d3.limitType());
        assertTrue(d3.retryAfterSeconds() >= 1);

        // Tenant B remains unaffected
        RateLimitDecision b1 = fallback.checkAndReserve(tenantB, 100);
        assertTrue(b1.allowed());
    }

    @Test
    @DisplayName("Refunds local RPM when fallback TPM is denied and reconciles TPM refunds")
    void rollsBackRpmOnTpmRejectAndReconciles() {
        Tenant tenant = Tenant.builder().id(UUID.randomUUID()).name("tpm-test").rpmLimit(10).tpmLimit(200).build();
        // Effective RPM = 5, Effective TPM = 100

        RateLimitDecision first = fallback.checkAndReserve(tenant, 80);
        assertTrue(first.allowed());
        assertEquals(4, first.rpmRemaining());
        assertEquals(20, first.tpmRemaining());

        // Exceeds remaining 20 TPM -> rejected, and RPM must stay at 4 (not drop to 3)
        RateLimitDecision second = fallback.checkAndReserve(tenant, 50);
        assertFalse(second.allowed());
        assertEquals(RateLimitDecision.LimitType.TPM, second.limitType());
        assertEquals(4, second.rpmRemaining());

        // Refund 60 unused TPM tokens from first call -> remaining becomes ~80
        long updatedTpm = fallback.reconcile(tenant.getId(), tenant.getTpmLimit(), 60);
        assertTrue(updatedTpm >= 80);
    }
}
