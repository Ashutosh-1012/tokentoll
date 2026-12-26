package com.gateway.llm_gateway.ratelimit;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.entity.Tenant;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Distributed per-tenant RPM and TPM rate limiter backed by Redis Lua token buckets
 * (executed via EVALSHA with automatic EVAL fallback on NOSCRIPT), plus monthly
 * token budget enforcement and fail-open local fallback during Redis outages.
 */
@Service
@Slf4j
public class RateLimiterService {

    private final StringRedisTemplate redisTemplate;
    private final MonthlyBudgetService monthlyBudgetService;
    private final LocalRateLimiterFallback localFallback;
    private final GatewayProperties gatewayProperties;
    private final MeterRegistry meterRegistry;

    private final DefaultRedisScript<List> acquireScript;
    private final DefaultRedisScript<Long> reconcileScript;

    @Autowired
    public RateLimiterService(StringRedisTemplate redisTemplate,
                              MonthlyBudgetService monthlyBudgetService,
                              LocalRateLimiterFallback localFallback,
                              GatewayProperties gatewayProperties,
                              ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(redisTemplate, monthlyBudgetService, localFallback, gatewayProperties,
                meterRegistryProvider.getIfAvailable());
    }

    public RateLimiterService(StringRedisTemplate redisTemplate,
                              MonthlyBudgetService monthlyBudgetService,
                              LocalRateLimiterFallback localFallback,
                              GatewayProperties gatewayProperties,
                              MeterRegistry meterRegistry) {
        this.redisTemplate = redisTemplate;
        this.monthlyBudgetService = monthlyBudgetService;
        this.localFallback = localFallback;
        this.gatewayProperties = gatewayProperties;
        this.meterRegistry = meterRegistry;

        this.acquireScript = new DefaultRedisScript<>();
        this.acquireScript.setLocation(new ClassPathResource("scripts/token_bucket_acquire.lua"));
        this.acquireScript.setResultType(List.class);

        this.reconcileScript = new DefaultRedisScript<>();
        this.reconcileScript.setLocation(new ClassPathResource("scripts/token_bucket_reconcile.lua"));
        this.reconcileScript.setResultType(Long.class);
    }

    /**
     * Checks monthly token budget, then atomically acquires 1 RPM token and
     * `estimatedTokens` TPM tokens. Rolls back the RPM token if TPM is denied.
     */
    public RateLimitDecision checkAndReserve(Tenant tenant, long estimatedTokens) {
        int rpmLimit = Math.max(1, tenant.getRpmLimit());
        int tpmLimit = Math.max(1, tenant.getTpmLimit());
        long tokenCost = Math.max(1L, estimatedTokens);

        // 1. Monthly token budget check (before touching RPM/TPM buckets)
        MonthlyBudgetService.BudgetStatus budgetStatus = monthlyBudgetService.checkBudgetStatus(tenant);
        if (budgetStatus == MonthlyBudgetService.BudgetStatus.EXHAUSTED) {
            recordRejection("budget");
            long retryAfter = monthlyBudgetService.secondsUntilNextMonth();
            return RateLimitDecision.rejected(
                    RateLimitDecision.LimitType.MONTHLY_BUDGET,
                    rpmLimit,
                    rpmLimit,
                    tpmLimit,
                    0L,
                    retryAfter,
                    false,
                    "Monthly token budget exhausted for tenant " + tenant.getName()
            );
        }
        if (budgetStatus == MonthlyBudgetService.BudgetStatus.REDIS_UNAVAILABLE) {
            return fallbackDecision(tenant, tokenCost);
        }

        UUID tenantId = tenant.getId();
        String rpmKey = rpmBucketKey(tenantId);
        String tpmKey = tpmBucketKey(tenantId);
        double rpmRate = rpmLimit / 60.0;
        double tpmRate = tpmLimit / 60.0;

        try {
            // 2. RPM token bucket
            BucketCheckResult rpmResult = executeAcquire(rpmKey, rpmLimit, rpmRate, 1L);
            if (!rpmResult.allowed()) {
                recordRejection("rpm");
                return RateLimitDecision.rejected(
                        RateLimitDecision.LimitType.RPM,
                        rpmLimit,
                        rpmResult.remaining(),
                        tpmLimit,
                        tpmLimit,
                        millisToSeconds(rpmResult.retryMs()),
                        false,
                        "Request rate limit (RPM) exceeded for tenant " + tenant.getName()
                );
            }

            // 3. TPM token bucket (pre-flight reservation)
            BucketCheckResult tpmResult = executeAcquire(tpmKey, tpmLimit, tpmRate, tokenCost);
            if (!tpmResult.allowed()) {
                // Refund the RPM token we just consumed so rejected requests don't burn RPM quota
                long restoredRpm = executeReconcile(rpmKey, rpmLimit, rpmRate, 1L, rpmResult.remaining() + 1);
                recordRejection("tpm");
                String msg = tokenCost > tpmLimit
                        ? "Estimated request tokens (" + tokenCost + ") exceed tenant TPM limit (" + tpmLimit + ")"
                        : "Token rate limit (TPM) exceeded for tenant " + tenant.getName();
                return RateLimitDecision.rejected(
                        RateLimitDecision.LimitType.TPM,
                        rpmLimit,
                        restoredRpm,
                        tpmLimit,
                        tpmResult.remaining(),
                        millisToSeconds(tpmResult.retryMs()),
                        false,
                        msg
                );
            }

            RateLimitReservation reservation = new RateLimitReservation(tenantId, tokenCost, tpmLimit, false);
            return RateLimitDecision.allowed(
                    rpmLimit,
                    rpmResult.remaining(),
                    tpmLimit,
                    tpmResult.remaining(),
                    false,
                    reservation
            );

        } catch (Exception ex) {
            // Failure Scenario 8: Redis unavailable -> fail open with conservative local bucket
            log.warn("Redis rate limiter unavailable for tenant '{}'; activating local fallback: {}",
                    tenant.getName(), ex.getMessage());
            recordRedisFallback();
            return fallbackDecision(tenant, tokenCost);
        }
    }

    private RateLimitDecision fallbackDecision(Tenant tenant, long tokenCost) {
        int rpmLimit = Math.max(1, tenant.getRpmLimit());
        int tpmLimit = Math.max(1, tenant.getTpmLimit());
        if (!gatewayProperties.getRateLimit().isRedisFallbackEnabled()) {
            RateLimitReservation noopReservation = new RateLimitReservation(tenant.getId(), tokenCost, tpmLimit, true);
            return RateLimitDecision.allowed(rpmLimit, rpmLimit, tpmLimit, tpmLimit, true, noopReservation);
        }
        return localFallback.checkAndReserve(tenant, tokenCost);
    }

    /**
     * Reconciles a prior TPM reservation against actual token usage.
     * Cache hits and provider failures pass cacheHit=true or actualTotalTokens=0
     * to refund the full pre-flight reservation without billing monthly usage.
     */
    public OptionalLong reconcile(Tenant tenant,
                                  RateLimitReservation reservation,
                                  int actualTotalTokens,
                                  boolean cacheHit) {
        if (tenant == null || reservation == null || !reservation.markReconciled()) {
            return OptionalLong.empty();
        }

        long billableTokens = cacheHit ? 0L : Math.max(0L, actualTotalTokens);
        long delta = reservation.reservedTokens() - billableTokens;
        int tpmLimit = Math.max(1, reservation.tpmLimit());

        OptionalLong updatedRemaining = OptionalLong.empty();
        if (reservation.fallbackUsed()) {
            if (gatewayProperties.getRateLimit().isRedisFallbackEnabled()) {
                long remaining = localFallback.reconcile(tenant.getId(), tpmLimit, delta);
                updatedRemaining = OptionalLong.of(remaining);
            }
        } else {
            try {
                long remaining = executeReconcile(
                        tpmBucketKey(tenant.getId()),
                        tpmLimit,
                        tpmLimit / 60.0,
                        delta,
                        0L
                );
                updatedRemaining = OptionalLong.of(remaining);
            } catch (Exception ex) {
                log.warn("Failed to reconcile TPM bucket in Redis for tenant {}: {}",
                        tenant.getName(), ex.getMessage());
                recordRedisFallback();
            }
        }

        if (billableTokens > 0) {
            monthlyBudgetService.recordActualTokens(tenant.getId(), billableTokens);
        }
        return updatedRemaining;
    }

    /**
     * Refunds the entire TPM reservation when a request fails before generating tokens
     * or is served from cache.
     */
    public OptionalLong refundAll(Tenant tenant, RateLimitReservation reservation) {
        return reconcile(tenant, reservation, 0, true);
    }

    private BucketCheckResult executeAcquire(String key, int capacity, double ratePerSec, long cost) {
        List<?> result = redisTemplate.execute(
                acquireScript,
                List.of(key),
                String.valueOf(capacity),
                formatRate(ratePerSec),
                String.valueOf(cost)
        );
        if (result == null || result.size() < 3) {
            throw new IllegalStateException("Unexpected null/short response from token_bucket_acquire.lua");
        }
        boolean allowed = toLong(result.get(0)) == 1L;
        long remaining = Math.max(0L, toLong(result.get(1)));
        long retryMs = Math.max(0L, toLong(result.get(2)));
        return new BucketCheckResult(allowed, remaining, retryMs);
    }

    private long executeReconcile(String key, int capacity, double ratePerSec, long delta, long defaultValue) {
        Long updated = redisTemplate.execute(
                reconcileScript,
                List.of(key),
                String.valueOf(capacity),
                formatRate(ratePerSec),
                String.valueOf(delta)
        );
        return updated != null ? Math.max(0L, updated) : defaultValue;
    }

    public static String rpmBucketKey(UUID tenantId) {
        return "rl:{" + tenantId + "}:rpm";
    }

    public static String tpmBucketKey(UUID tenantId) {
        return "rl:{" + tenantId + "}:tpm";
    }

    private String formatRate(double ratePerSec) {
        return String.format(Locale.ROOT, "%.6f", ratePerSec);
    }

    private long toLong(Object val) {
        if (val instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(String.valueOf(val));
    }

    private long millisToSeconds(long millis) {
        return Math.max(1L, (long) Math.ceil(millis / 1000.0));
    }

    private void recordRejection(String limitTag) {
        if (meterRegistry != null) {
            meterRegistry.counter("gateway.ratelimit.rejections", "limit", limitTag).increment();
        }
    }

    private void recordRedisFallback() {
        if (meterRegistry != null) {
            meterRegistry.counter("gateway.ratelimit.redis.fallback").increment();
        }
    }

    private record BucketCheckResult(boolean allowed, long remaining, long retryMs) {}
}
