package com.gateway.llm_gateway.ratelimit;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.entity.TenantMonthlyUsage;
import com.gateway.llm_gateway.repository.TenantMonthlyUsageRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Enforces and persists per-tenant monthly token budgets.
 *
 * Hot path uses Redis counter `budget:{tenantId}:{yyyyMM}` (UTC) so budget checks
 * stay O(1) without touching PostgreSQL on every request. A scheduled background
 * job flushes modified counters back to `tenant_monthly_usage` in PostgreSQL via
 * an idempotent GREATEST() upsert.
 */
@Service
@Slf4j
public class MonthlyBudgetService {

    private static final DateTimeFormatter YEAR_MONTH_FMT = DateTimeFormatter.ofPattern("yyyyMM");

    private final StringRedisTemplate redisTemplate;
    private final TenantMonthlyUsageRepository usageRepository;
    private final GatewayProperties gatewayProperties;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    private final DefaultRedisScript<Long> incrementBudgetScript;
    private final Set<TenantMonth> dirtyBuckets = ConcurrentHashMap.newKeySet();
    private final Cache<String, Boolean> hydratedKeys = Caffeine.newBuilder()
            .expireAfterWrite(10, TimeUnit.MINUTES)
            .maximumSize(10_000)
            .build();

    @Autowired
    public MonthlyBudgetService(StringRedisTemplate redisTemplate,
                                TenantMonthlyUsageRepository usageRepository,
                                GatewayProperties gatewayProperties,
                                ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(redisTemplate, usageRepository, gatewayProperties,
                meterRegistryProvider.getIfAvailable(), Clock.systemUTC());
    }

    public MonthlyBudgetService(StringRedisTemplate redisTemplate,
                                TenantMonthlyUsageRepository usageRepository,
                                GatewayProperties gatewayProperties,
                                MeterRegistry meterRegistry,
                                Clock clock) {
        this.redisTemplate = redisTemplate;
        this.usageRepository = usageRepository;
        this.gatewayProperties = gatewayProperties;
        this.meterRegistry = meterRegistry;
        this.clock = clock;

        this.incrementBudgetScript = new DefaultRedisScript<>();
        this.incrementBudgetScript.setLocation(new ClassPathResource("scripts/monthly_budget_increment.lua"));
        this.incrementBudgetScript.setResultType(Long.class);
    }

    public enum BudgetStatus {
        OK,
        EXHAUSTED,
        REDIS_UNAVAILABLE
    }

    /**
     * Checks whether the tenant has reached or exceeded its monthly token budget,
     * distinguishing Redis outages so callers avoid a second Redis timeout.
     */
    public BudgetStatus checkBudgetStatus(Tenant tenant) {
        if (tenant == null || tenant.getMonthlyTokenBudget() == null || tenant.getMonthlyTokenBudget() <= 0) {
            return BudgetStatus.OK;
        }
        String ym = currentYearMonth();
        String key = budgetKey(tenant.getId(), ym);

        try {
            String raw = redisTemplate.opsForValue().get(key);
            long used;
            if (raw == null) {
                long dbUsed = loadDbUsageSafe(tenant.getId(), ym);
                long ttlSeconds = Math.max(60L, gatewayProperties.getRateLimit().getBudgetKeyTtlSeconds());
                Boolean initialized = redisTemplate.opsForValue()
                        .setIfAbsent(key, String.valueOf(dbUsed), Duration.ofSeconds(ttlSeconds));
                hydratedKeys.put(key, Boolean.TRUE);
                if (Boolean.TRUE.equals(initialized)) {
                    used = dbUsed;
                } else {
                    String refreshed = redisTemplate.opsForValue().get(key);
                    used = refreshed != null ? parseLongSafe(refreshed) : dbUsed;
                }
            } else {
                hydratedKeys.put(key, Boolean.TRUE);
                used = parseLongSafe(raw);
            }
            return used >= tenant.getMonthlyTokenBudget() ? BudgetStatus.EXHAUSTED : BudgetStatus.OK;
        } catch (Exception e) {
            log.warn("Redis monthly budget check failed for tenant {}; failing open: {}",
                    tenant.getName(), e.getMessage());
            recordFallbackMetric();
            return BudgetStatus.REDIS_UNAVAILABLE;
        }
    }

    /**
     * Convenience boolean wrapper; fails open if Redis is unavailable.
     */
    public boolean isBudgetExhausted(Tenant tenant) {
        return checkBudgetStatus(tenant) == BudgetStatus.EXHAUSTED;
    }

    /**
     * Records actual consumed tokens against the monthly budget counter in Redis
     * and schedules the tenant-month key for PostgreSQL flush.
     */
    public void recordActualTokens(UUID tenantId, long actualTokens) {
        if (tenantId == null || actualTokens <= 0) {
            return;
        }
        String ym = currentYearMonth();
        String key = budgetKey(tenantId, ym);
        long ttlSeconds = Math.max(60L, gatewayProperties.getRateLimit().getBudgetKeyTtlSeconds());

        try {
            long seed = Boolean.TRUE.equals(hydratedKeys.getIfPresent(key))
                    ? 0L
                    : loadDbUsageSafe(tenantId, ym);

            redisTemplate.execute(
                    incrementBudgetScript,
                    List.of(key),
                    String.valueOf(seed),
                    String.valueOf(actualTokens),
                    String.valueOf(ttlSeconds)
            );
            hydratedKeys.put(key, Boolean.TRUE);
            dirtyBuckets.add(new TenantMonth(tenantId, ym));
        } catch (Exception e) {
            log.warn("Redis monthly budget increment failed for tenant {}; recording directly to Postgres: {}",
                    tenantId, e.getMessage());
            recordFallbackMetric();
            try {
                usageRepository.addUsageFallback(tenantId, ym, actualTokens);
            } catch (Exception dbEx) {
                log.error("Failed fallback monthly usage write to Postgres for tenant {}: {}",
                        tenantId, dbEx.getMessage());
            }
        }
    }

    /**
     * Periodically flushes modified Redis monthly counters into PostgreSQL.
     */
    @Scheduled(fixedDelayString = "${gateway.rate-limit.budget-flush-interval-ms:5000}")
    public void flushDirtyBudgetsToPostgres() {
        if (dirtyBuckets.isEmpty()) {
            return;
        }
        List<TenantMonth> snapshot = List.copyOf(dirtyBuckets);
        for (TenantMonth entry : snapshot) {
            String key = budgetKey(entry.tenantId(), entry.yearMonth());
            try {
                String raw = redisTemplate.opsForValue().get(key);
                if (raw == null) {
                    dirtyBuckets.remove(entry);
                    continue;
                }
                long tokensUsed = parseLongSafe(raw);
                usageRepository.upsertMaxUsage(entry.tenantId(), entry.yearMonth(), tokensUsed);
                dirtyBuckets.remove(entry);
            } catch (Exception e) {
                log.warn("Failed flushing monthly usage for tenant {} ({}): {}",
                        entry.tenantId(), entry.yearMonth(), e.getMessage());
            }
        }
    }

    /**
     * Seconds remaining until the next UTC calendar month starts (used for Retry-After on 429 quota_exceeded).
     */
    public long secondsUntilNextMonth() {
        Instant now = clock.instant();
        YearMonth nextMonth = YearMonth.from(now.atOffset(ZoneOffset.UTC)).plusMonths(1);
        Instant resetAt = nextMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        return Math.max(1L, Duration.between(now, resetAt).getSeconds());
    }

    public String currentYearMonth() {
        return YearMonth.from(clock.instant().atOffset(ZoneOffset.UTC)).format(YEAR_MONTH_FMT);
    }

    public static String budgetKey(UUID tenantId, String yearMonth) {
        return "budget:{" + tenantId + "}:" + yearMonth;
    }

    private long loadDbUsageSafe(UUID tenantId, String yearMonth) {
        try {
            return usageRepository.findByTenantIdAndYearMonth(tenantId, yearMonth)
                    .map(TenantMonthlyUsage::getTokensUsed)
                    .orElse(0L);
        } catch (Exception e) {
            log.warn("Could not read tenant_monthly_usage from DB for {}: {}", tenantId, e.getMessage());
            return 0L;
        }
    }

    private long parseLongSafe(String raw) {
        try {
            return Math.max(0L, Long.parseLong(raw.trim()));
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private void recordFallbackMetric() {
        if (meterRegistry != null) {
            meterRegistry.counter("gateway.ratelimit.redis.fallback").increment();
        }
    }

    public record TenantMonth(UUID tenantId, String yearMonth) {}
}
