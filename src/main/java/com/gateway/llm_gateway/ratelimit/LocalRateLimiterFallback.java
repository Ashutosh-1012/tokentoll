package com.gateway.llm_gateway.ratelimit;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.entity.Tenant;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Conservative per-instance in-memory token bucket fallback used ONLY when Redis
 * is unreachable or times out (Failure Scenario 8 in docs/security-and-failure-scenarios.md).
 *
 * Uses ReentrantLock (never synchronized) to avoid pinning Java 21 virtual threads.
 */
@Component
@RequiredArgsConstructor
public class LocalRateLimiterFallback {

    private final GatewayProperties gatewayProperties;

    private final Cache<String, LocalBucket> buckets = Caffeine.newBuilder()
            .expireAfterAccess(5, TimeUnit.MINUTES)
            .maximumSize(10_000)
            .build();

    public RateLimitDecision checkAndReserve(Tenant tenant, long estimatedTokens) {
        double scale = normalizeScale(gatewayProperties.getRateLimit().getRedisFallbackScale());
        int configuredRpm = Math.max(1, tenant.getRpmLimit());
        int configuredTpm = Math.max(1, tenant.getTpmLimit());

        int fallbackRpm = Math.max(1, (int) Math.floor(configuredRpm * scale));
        int fallbackTpm = Math.max(1, (int) Math.floor(configuredTpm * scale));

        UUID tenantId = tenant.getId();
        LocalBucket rpmBucket = buckets.get(tenantId + ":rpm", k -> new LocalBucket(fallbackRpm));
        AcquireResult rpmResult = rpmBucket.tryAcquire(fallbackRpm, fallbackRpm / 60.0, 1);

        if (!rpmResult.allowed()) {
            return RateLimitDecision.rejected(
                    RateLimitDecision.LimitType.RPM,
                    fallbackRpm,
                    rpmResult.remaining(),
                    fallbackTpm,
                    fallbackTpm,
                    millisToSeconds(rpmResult.retryMs()),
                    true,
                    "Fallback RPM limit exceeded for tenant " + tenant.getName()
            );
        }

        LocalBucket tpmBucket = buckets.get(tenantId + ":tpm", k -> new LocalBucket(fallbackTpm));
        AcquireResult tpmResult = tpmBucket.tryAcquire(fallbackTpm, fallbackTpm / 60.0, estimatedTokens);

        if (!tpmResult.allowed()) {
            long restoredRpm = rpmBucket.reconcile(fallbackRpm, fallbackRpm / 60.0, 1);
            return RateLimitDecision.rejected(
                    RateLimitDecision.LimitType.TPM,
                    fallbackRpm,
                    restoredRpm,
                    fallbackTpm,
                    tpmResult.remaining(),
                    millisToSeconds(tpmResult.retryMs()),
                    true,
                    "Fallback TPM limit exceeded for tenant " + tenant.getName()
            );
        }

        RateLimitReservation reservation = new RateLimitReservation(tenantId, estimatedTokens, fallbackTpm, true);
        return RateLimitDecision.allowed(
                fallbackRpm,
                rpmResult.remaining(),
                fallbackTpm,
                tpmResult.remaining(),
                true,
                reservation
        );
    }

    public long reconcile(UUID tenantId, int configuredTpmLimit, long delta) {
        double scale = normalizeScale(gatewayProperties.getRateLimit().getRedisFallbackScale());
        int fallbackTpm = Math.max(1, (int) Math.floor(Math.max(1, configuredTpmLimit) * scale));
        LocalBucket tpmBucket = buckets.getIfPresent(tenantId + ":tpm");
        if (tpmBucket == null) {
            return fallbackTpm;
        }
        return tpmBucket.reconcile(fallbackTpm, fallbackTpm / 60.0, delta);
    }

    private double normalizeScale(double scale) {
        if (scale <= 0.0 || scale > 1.0) {
            return 0.5;
        }
        return scale;
    }

    private long millisToSeconds(long millis) {
        return Math.max(1L, (long) Math.ceil(millis / 1000.0));
    }

    private record AcquireResult(boolean allowed, long remaining, long retryMs) {}

    private static final class LocalBucket {
        private final ReentrantLock lock = new ReentrantLock();
        private double tokens;
        private long lastRefillNanos;

        LocalBucket(double initialTokens) {
            this.tokens = initialTokens;
            this.lastRefillNanos = System.nanoTime();
        }

        AcquireResult tryAcquire(double capacity, double ratePerSec, long cost) {
            lock.lock();
            try {
                refill(capacity, ratePerSec);
                if (tokens >= cost) {
                    tokens -= cost;
                    return new AcquireResult(true, (long) Math.floor(tokens), 0L);
                }
                long retryMs = (long) Math.ceil(((cost - tokens) / ratePerSec) * 1000.0);
                return new AcquireResult(false, (long) Math.floor(tokens), Math.max(1L, retryMs));
            } finally {
                lock.unlock();
            }
        }

        long reconcile(double capacity, double ratePerSec, long delta) {
            lock.lock();
            try {
                refill(capacity, ratePerSec);
                tokens = Math.max(0.0, Math.min(capacity, tokens + delta));
                return (long) Math.floor(tokens);
            } finally {
                lock.unlock();
            }
        }

        private void refill(double capacity, double ratePerSec) {
            long now = System.nanoTime();
            double elapsedSec = Math.max(0L, now - lastRefillNanos) / 1_000_000_000.0;
            tokens = Math.min(capacity, tokens + elapsedSec * ratePerSec);
            lastRefillNanos = now;
        }
    }
}
