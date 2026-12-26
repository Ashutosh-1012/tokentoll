package com.gateway.llm_gateway.anomaly;

import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysis;

import java.time.Instant;
import java.util.UUID;

/**
 * Structured anomaly alert raised by AnomalyDetectionService, optionally carrying
 * the auto-triggered IncidentAnalysis generated from RAG + digests + runbooks.
 */
public record AnomalyAlert(
        UUID id,
        AnomalyType type,
        String severity,
        String summary,
        String provider,
        Instant windowStart,
        Instant windowEnd,
        Instant detectedAt,
        int sampleCount,
        double metricValue,
        double threshold,
        IncidentAnalysis analysis
) {
    public enum AnomalyType {
        ERROR_BURST,
        RATE_LIMIT_STORM,
        LATENCY_SPIKE,
        COST_SPIKE
    }
}
