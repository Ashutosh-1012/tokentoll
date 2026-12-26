package com.gateway.llm_gateway.anomaly;

import java.time.Instant;
import java.util.UUID;

/**
 * Immutable usage event published to Kafka (llm-gateway-usage-events) and evaluated
 * by AnomalyDetectionService over a sliding time window.
 */
public record UsageEvent(
        UUID tenantId,
        String providerId,
        String model,
        int statusCode,
        boolean cacheHit,
        int failoverCount,
        int promptTokens,
        int completionTokens,
        int latencyMs,
        String errorType,
        Instant timestamp
) {
    public int totalTokens() {
        return Math.max(0, promptTokens) + Math.max(0, completionTokens);
    }
}
