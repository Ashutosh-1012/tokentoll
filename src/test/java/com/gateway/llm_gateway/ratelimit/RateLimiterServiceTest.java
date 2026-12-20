package com.gateway.llm_gateway.ratelimit;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.entity.Tenant;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RateLimiterServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private MonthlyBudgetService monthlyBudgetService;

    private LocalRateLimiterFallback localFallback;
    private SimpleMeterRegistry meterRegistry;
    private RateLimiterService rateLimiterService;

    @BeforeEach
    void setUp() {
        GatewayProperties props = new GatewayProperties();
        props.getRateLimit().setRedisFallbackScale(0.5);
        localFallback = new LocalRateLimiterFallback(props);
        meterRegistry = new SimpleMeterRegistry();
        rateLimiterService = new RateLimiterService(
                redisTemplate,
                monthlyBudgetService,
                localFallback,
                props,
                meterRegistry
        );
    }

    private Tenant sampleTenant() {
        return Tenant.builder()
                .id(UUID.randomUUID())
                .name("acme")
                .rpmLimit(60)
                .tpmLimit(10_000)
                .monthlyTokenBudget(1_000_000L)
                .build();
    }

    @Test
    @DisplayName("Rejects immediately with MONTHLY_BUDGET when monthly quota is exhausted")
    void rejectsWhenMonthlyBudgetExhausted() {
        Tenant tenant = sampleTenant();
        when(monthlyBudgetService.checkBudgetStatus(tenant))
                .thenReturn(MonthlyBudgetService.BudgetStatus.EXHAUSTED);
        when(monthlyBudgetService.secondsUntilNextMonth()).thenReturn(86_400L);

        RateLimitDecision decision = rateLimiterService.checkAndReserve(tenant, 200);

        assertFalse(decision.allowed());
        assertEquals(RateLimitDecision.LimitType.MONTHLY_BUDGET, decision.limitType());
        assertEquals(86_400L, decision.retryAfterSeconds());
        verifyNoInteractions(redisTemplate);
        assertEquals(1.0, meterRegistry.counter("gateway.ratelimit.rejections", "limit", "budget").count());
    }

    @Test
    @DisplayName("Rejects with RPM when request bucket is empty without touching TPM")
    void rejectsWhenRpmBucketEmpty() {
        Tenant tenant = sampleTenant();
        when(monthlyBudgetService.checkBudgetStatus(tenant)).thenReturn(MonthlyBudgetService.BudgetStatus.OK);
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of(RateLimiterService.rpmBucketKey(tenant.getId()))),
                any(), any(), eq("1")))
                .thenReturn(List.of(0L, 0L, 1250L));

        RateLimitDecision decision = rateLimiterService.checkAndReserve(tenant, 200);

        assertFalse(decision.allowed());
        assertEquals(RateLimitDecision.LimitType.RPM, decision.limitType());
        assertEquals(2L, decision.retryAfterSeconds());
        verify(redisTemplate, times(1)).execute(any(RedisScript.class), anyList(), any(), any(), any());
    }

    @Test
    @DisplayName("Rolls back 1 RPM token when TPM bucket denies reservation")
    void rollsBackRpmWhenTpmDenied() {
        Tenant tenant = sampleTenant();
        String rpmKey = RateLimiterService.rpmBucketKey(tenant.getId());
        String tpmKey = RateLimiterService.tpmBucketKey(tenant.getId());

        when(monthlyBudgetService.checkBudgetStatus(tenant)).thenReturn(MonthlyBudgetService.BudgetStatus.OK);
        // First call to rpmKey acquires 1 token (remaining 59); third call rolls back 1 token (restored 60)
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of(rpmKey)), any(), any(), eq("1")))
                .thenReturn(List.of(1L, 59L, 0L))
                .thenReturn(60L);
        // TPM acquire fails (remaining 100, retry 4500ms)
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of(tpmKey)), any(), any(), eq("500")))
                .thenReturn(List.of(0L, 100L, 4500L));

        RateLimitDecision decision = rateLimiterService.checkAndReserve(tenant, 500);

        assertFalse(decision.allowed());
        assertEquals(RateLimitDecision.LimitType.TPM, decision.limitType());
        assertEquals(5L, decision.retryAfterSeconds());
        assertEquals(60L, decision.rpmRemaining());
        assertEquals(100L, decision.tpmRemaining());
        verify(redisTemplate, times(3)).execute(any(RedisScript.class), anyList(), any(), any(), any());
    }

    @Test
    @DisplayName("Reconciles unused TPM tokens once and bills actual usage to monthly budget")
    void reconcilesOnceAndBillsMonthlyBudget() {
        Tenant tenant = sampleTenant();
        String rpmKey = RateLimiterService.rpmBucketKey(tenant.getId());
        String tpmKey = RateLimiterService.tpmBucketKey(tenant.getId());

        when(monthlyBudgetService.checkBudgetStatus(tenant)).thenReturn(MonthlyBudgetService.BudgetStatus.OK);
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of(rpmKey)), any(), any(), eq("1")))
                .thenReturn(List.of(1L, 59L, 0L));
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of(tpmKey)), any(), any(), eq("500")))
                .thenReturn(List.of(1L, 9500L, 0L));

        RateLimitDecision decision = rateLimiterService.checkAndReserve(tenant, 500);
        assertTrue(decision.allowed());
        assertNotNull(decision.reservation());

        when(redisTemplate.execute(any(RedisScript.class), eq(List.of(tpmKey)), any(), any(), eq("380")))
                .thenReturn(9880L);

        OptionalLong updated = rateLimiterService.reconcile(tenant, decision.reservation(), 120, false);
        assertEquals(OptionalLong.of(9880L), updated);
        verify(monthlyBudgetService).recordActualTokens(tenant.getId(), 120L);

        // Second reconcile call must be a no-op (idempotent)
        OptionalLong duplicate = rateLimiterService.reconcile(tenant, decision.reservation(), 120, false);
        assertTrue(duplicate.isEmpty());
        verify(monthlyBudgetService, times(1)).recordActualTokens(any(), anyLong());
    }

    @Test
    @DisplayName("Cache hit or failure refund restores full TPM reservation and bills 0 monthly tokens")
    void refundAllRestoresFullReservation() {
        Tenant tenant = sampleTenant();
        RateLimitReservation reservation = new RateLimitReservation(tenant.getId(), 400L, 10_000, false);
        String tpmKey = RateLimiterService.tpmBucketKey(tenant.getId());

        when(redisTemplate.execute(any(RedisScript.class), eq(List.of(tpmKey)), any(), any(), eq("400")))
                .thenReturn(10_000L);

        OptionalLong updated = rateLimiterService.refundAll(tenant, reservation);

        assertEquals(OptionalLong.of(10_000L), updated);
        verifyNoInteractions(monthlyBudgetService);
    }

    @Test
    @DisplayName("Fails open using conservative local fallback when Redis throws connection error")
    void failsOpenOnRedisOutage() {
        Tenant tenant = sampleTenant();
        when(monthlyBudgetService.checkBudgetStatus(tenant)).thenReturn(MonthlyBudgetService.BudgetStatus.OK);
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("Connection refused"));

        RateLimitDecision decision = rateLimiterService.checkAndReserve(tenant, 100);

        assertTrue(decision.allowed());
        assertTrue(decision.fallbackUsed());
        assertEquals(30, decision.rpmLimit()); // 60 * 0.5
        assertEquals(5000, decision.tpmLimit()); // 10_000 * 0.5
        assertEquals(1.0, meterRegistry.counter("gateway.ratelimit.redis.fallback").count());
    }
}
