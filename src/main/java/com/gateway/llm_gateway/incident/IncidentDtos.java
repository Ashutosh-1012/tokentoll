package com.gateway.llm_gateway.incident;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * DTOs matching docs/openapi.yaml schemas for /admin/incidents/analyze and /admin/incidents/ask.
 */
public final class IncidentDtos {

    private IncidentDtos() {}

    public record IncidentAnalyzeRequest(
            @NotNull Instant from,
            @NotNull Instant to,
            UUID tenantId,
            String provider
    ) {}

    public record Citation(
            String type,       // "metric", "log_digest", or "runbook"
            String reference,
            String excerpt
    ) {}

    public record IncidentAnalysis(
            String summary,
            String probableCause,
            String confidence, // "low", "medium", or "high"
            List<Citation> evidence,
            List<String> recommendedActions,
            Instant windowFrom,
            Instant windowTo,
            Instant generatedAt
    ) {}

    public record AskRequest(
            @NotBlank @Size(max = 1000) String question,
            Instant from,
            Instant to
    ) {}

    public record AskResponse(
            String answer,
            List<Citation> citations
    ) {}

    public record IncidentDoc(
            UUID id,
            String source,
            String referenceId,
            String title,
            String content,
            double similarity
    ) {}

    public record WindowMetrics(
            long totalRequests,
            long error5xxCount,
            long error429Count,
            long cacheHits,
            long cacheMisses,
            long totalFailovers,
            int p95LatencyMs,
            String topProvider,
            String topErrorType,
            String breakerSummary
    ) {
        public double errorRate() {
            return totalRequests == 0 ? 0.0 : (double) error5xxCount / totalRequests;
        }

        public double rateLimitRate() {
            return totalRequests == 0 ? 0.0 : (double) error429Count / totalRequests;
        }

        public double cacheHitRatio() {
            long eligible = cacheHits + cacheMisses;
            return eligible == 0 ? 0.0 : (double) cacheHits / eligible;
        }
    }

    public static class IncidentAnalysisException extends RuntimeException {
        public IncidentAnalysisException(String message) {
            super(message);
        }

        public IncidentAnalysisException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
