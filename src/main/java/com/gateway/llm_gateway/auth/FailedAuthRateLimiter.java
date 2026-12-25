package com.gateway.llm_gateway.auth;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Throttles repeated failed API-key authentication attempts per source IP
 * over a 60-second window (security-and-failure-scenarios.md A2 / A3).
 */
@Component
public class FailedAuthRateLimiter {

    private final int maxFailuresPerMinute;
    private final Cache<String, AtomicInteger> failureCounts;

    @Autowired
    public FailedAuthRateLimiter(GatewayProperties properties) {
        this(Math.max(1, properties.getSecurity().getMaxFailedAuthPerMinute()));
    }

    public FailedAuthRateLimiter(int maxFailuresPerMinute) {
        this.maxFailuresPerMinute = Math.max(1, maxFailuresPerMinute);
        this.failureCounts = Caffeine.newBuilder()
                .expireAfterWrite(60, TimeUnit.SECONDS)
                .maximumSize(50_000)
                .build();
    }

    public boolean isBlocked(String clientIp) {
        String key = normalizeIp(clientIp);
        AtomicInteger counter = failureCounts.getIfPresent(key);
        return counter != null && counter.get() >= maxFailuresPerMinute;
    }

    public void recordFailure(String clientIp) {
        String key = normalizeIp(clientIp);
        failureCounts.get(key, k -> new AtomicInteger(0)).incrementAndGet();
    }

    public void reset(String clientIp) {
        failureCounts.invalidate(normalizeIp(clientIp));
    }

    private String normalizeIp(String clientIp) {
        return (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
    }
}
