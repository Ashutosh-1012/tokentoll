package com.gateway.llm_gateway.ratelimit;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.entity.TenantMonthlyUsage;
import com.gateway.llm_gateway.repository.TenantMonthlyUsageRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MonthlyBudgetServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    @Mock
    private TenantMonthlyUsageRepository usageRepository;

    private SimpleMeterRegistry meterRegistry;
    private MonthlyBudgetService service;

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-16T10:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        meterRegistry = new SimpleMeterRegistry();
        service = new MonthlyBudgetService(
                redisTemplate,
                usageRepository,
                new GatewayProperties(),
                meterRegistry,
                FIXED_CLOCK
        );
    }

    @Test
    @DisplayName("Hydrates monthly usage from Postgres on Redis miss and detects exhaustion")
    void hydratesFromPostgresAndDetectsExhaustedBudget() {
        UUID tenantId = UUID.randomUUID();
        Tenant tenant = Tenant.builder().id(tenantId).name("acme").monthlyTokenBudget(1000L).build();
        String key = MonthlyBudgetService.budgetKey(tenantId, "202612");

        when(valueOps.get(key)).thenReturn(null, "1000");
        when(usageRepository.findByTenantIdAndYearMonth(tenantId, "202612"))
                .thenReturn(Optional.of(TenantMonthlyUsage.builder()
                        .tenantId(tenantId).yearMonth("202612").tokensUsed(1000L).build()));

        MonthlyBudgetService.BudgetStatus status = service.checkBudgetStatus(tenant);

        assertEquals(MonthlyBudgetService.BudgetStatus.EXHAUSTED, status);
        verify(valueOps).setIfAbsent(eq(key), eq("1000"), any(Duration.class));
    }

    @Test
    @DisplayName("Fails open with REDIS_UNAVAILABLE and records fallback metric when Redis fails")
    void failsOpenWhenRedisDown() {
        UUID tenantId = UUID.randomUUID();
        Tenant tenant = Tenant.builder().id(tenantId).name("acme").monthlyTokenBudget(1000L).build();

        when(valueOps.get(anyString())).thenThrow(new RedisConnectionFailureException("Redis down"));

        MonthlyBudgetService.BudgetStatus status = service.checkBudgetStatus(tenant);

        assertEquals(MonthlyBudgetService.BudgetStatus.REDIS_UNAVAILABLE, status);
        assertEquals(1.0, meterRegistry.counter("gateway.ratelimit.redis.fallback").count());
    }

    @Test
    @DisplayName("Records actual tokens in Redis and flushes dirty counter to Postgres")
    void recordsAndFlushesDirtyCounter() {
        UUID tenantId = UUID.randomUUID();
        String key = MonthlyBudgetService.budgetKey(tenantId, "202612");

        when(usageRepository.findByTenantIdAndYearMonth(tenantId, "202612")).thenReturn(Optional.empty());
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of(key)), any(), any(), any()))
                .thenReturn(350L);
        when(valueOps.get(key)).thenReturn("350");

        service.recordActualTokens(tenantId, 350);
        service.flushDirtyBudgetsToPostgres();

        verify(usageRepository).upsertMaxUsage(tenantId, "202612", 350L);
    }

    @Test
    @DisplayName("Falls back to direct Postgres additive write when Redis increment fails")
    void writesDirectlyToPostgresWhenRedisIncrementFails() {
        UUID tenantId = UUID.randomUUID();
        when(usageRepository.findByTenantIdAndYearMonth(tenantId, "202612")).thenReturn(Optional.empty());
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("Redis down"));

        service.recordActualTokens(tenantId, 250);

        verify(usageRepository).addUsageFallback(tenantId, "202612", 250L);
    }
}
