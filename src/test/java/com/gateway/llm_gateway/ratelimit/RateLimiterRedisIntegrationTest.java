package com.gateway.llm_gateway.ratelimit;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.entity.TenantMonthlyUsage;
import com.gateway.llm_gateway.repository.TenantMonthlyUsageRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Real Redis 7 Lua integration test powered by Testcontainers.
 * Automatically skipped when Docker is unavailable; runs in CI and local Docker environments.
 */
@Testcontainers(disabledWithoutDocker = true)
@ExtendWith(MockitoExtension.class)
class RateLimiterRedisIntegrationTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redisTemplate;

    @Mock
    private TenantMonthlyUsageRepository usageRepository;

    private MonthlyBudgetService monthlyBudgetService;
    private RateLimiterService rateLimiterService;

    @BeforeAll
    static void initRedis() {
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration(
                REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory = new LettuceConnectionFactory(config);
        connectionFactory.afterPropertiesSet();
        redisTemplate = new StringRedisTemplate(connectionFactory);
        redisTemplate.afterPropertiesSet();
    }

    @AfterAll
    static void closeRedis() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @BeforeEach
    void setUp() {
        redisTemplate.execute((RedisCallback<Object>) conn -> {
            conn.serverCommands().flushAll();
            return null;
        });

        GatewayProperties properties = new GatewayProperties();
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-16T12:00:00Z"), ZoneOffset.UTC);

        monthlyBudgetService = new MonthlyBudgetService(
                redisTemplate, usageRepository, properties, meterRegistry, fixedClock);
        rateLimiterService = new RateLimiterService(
                redisTemplate,
                monthlyBudgetService,
                new LocalRateLimiterFallback(properties),
                properties,
                meterRegistry
        );
    }

    @Test
    @DisplayName("Lua token bucket enforces exact RPM burst atomically across concurrent virtual threads")
    void atomicRpmBurstAcrossVirtualThreads() throws Exception {
        Tenant tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .name("concurrent-tenant")
                .rpmLimit(5)
                .tpmLimit(100_000)
                .monthlyTokenBudget(10_000_000L)
                .build();

        int allowedCount = 0;
        int rejectedCount = 0;

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<RateLimitDecision>> tasks = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                tasks.add(() -> rateLimiterService.checkAndReserve(tenant, 10));
            }
            List<Future<RateLimitDecision>> futures = executor.invokeAll(tasks);
            for (Future<RateLimitDecision> f : futures) {
                RateLimitDecision d = f.get();
                assertFalse(d.fallbackUsed());
                if (d.allowed()) {
                    allowedCount++;
                } else {
                    rejectedCount++;
                    assertEquals(RateLimitDecision.LimitType.RPM, d.limitType());
                }
            }
        }

        assertEquals(5, allowedCount);
        assertEquals(15, rejectedCount);
    }

    @Test
    @DisplayName("TPM reserve-and-reconcile refunds unused tokens and rolls back RPM on TPM denial")
    void tpmReserveReconcileAndRpmRollback() {
        Tenant tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .name("tpm-tenant")
                .rpmLimit(10)
                .tpmLimit(100)
                .monthlyTokenBudget(1_000_000L)
                .build();

        // 1. Reserve 80 of 100 TPM -> allowed (RPM 9 left, TPM ~20 left)
        RateLimitDecision first = rateLimiterService.checkAndReserve(tenant, 80);
        assertTrue(first.allowed());
        assertEquals(9, first.rpmRemaining());
        assertTrue(first.tpmRemaining() <= 21);

        // 2. Ask for 50 TPM -> denied (TPM), must roll back RPM back to 9!
        RateLimitDecision denied = rateLimiterService.checkAndReserve(tenant, 50);
        assertFalse(denied.allowed());
        assertEquals(RateLimitDecision.LimitType.TPM, denied.limitType());
        assertEquals(9, denied.rpmRemaining());

        // 3. Reconcile request 1 with actual=25 -> refunds 55 tokens -> ~75 TPM left
        OptionalLong afterReconcile = rateLimiterService.reconcile(tenant, first.reservation(), 25, false);
        assertTrue(afterReconcile.isPresent());
        assertTrue(afterReconcile.getAsLong() >= 75);

        // 4. Subsequent request for 60 TPM now succeeds (RPM goes from 9 to 8)
        RateLimitDecision third = rateLimiterService.checkAndReserve(tenant, 60);
        assertTrue(third.allowed());
        assertEquals(8, third.rpmRemaining());
    }

    @Test
    @DisplayName("EVALSHA automatically recovers after Redis SCRIPT FLUSH and enforces monthly budget")
    void evalshaReloadsAfterScriptFlushAndEnforcesMonthlyBudget() {
        UUID tenantId = UUID.randomUUID();
        Tenant tenant = Tenant.builder()
                .id(tenantId)
                .name("budget-tenant")
                .rpmLimit(60)
                .tpmLimit(10_000)
                .monthlyTokenBudget(100L)
                .build();

        when(usageRepository.findByTenantIdAndYearMonth(tenantId, "202612"))
                .thenReturn(Optional.of(TenantMonthlyUsage.builder()
                        .tenantId(tenantId).yearMonth("202612").tokensUsed(40L).build()));

        // First call loads scripts into Redis cache
        RateLimitDecision first = rateLimiterService.checkAndReserve(tenant, 60);
        assertTrue(first.allowed());

        // Flush Redis script cache to prove Spring Data Redis EVALSHA -> NOSCRIPT -> EVAL reload works
        redisTemplate.execute((RedisCallback<Object>) conn -> {
            conn.scriptingCommands().scriptFlush();
            return null;
        });

        // Reconcile 60 actual tokens -> total monthly usage becomes 40 + 60 = 100
        rateLimiterService.reconcile(tenant, first.reservation(), 60, false);

        // Next request hits monthly budget exhaustion (100 >= 100)
        RateLimitDecision exhausted = rateLimiterService.checkAndReserve(tenant, 10);
        assertFalse(exhausted.allowed());
        assertEquals(RateLimitDecision.LimitType.MONTHLY_BUDGET, exhausted.limitType());

        // Flush dirty budget counter back to Postgres
        monthlyBudgetService.flushDirtyBudgetsToPostgres();
        verify(usageRepository).upsertMaxUsage(tenantId, "202612", 100L);
    }
}
