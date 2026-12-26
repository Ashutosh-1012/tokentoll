package com.gateway.llm_gateway.anomaly;

import com.gateway.llm_gateway.anomaly.AnomalyAlert.AnomalyType;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.incident.DigestJob;
import com.gateway.llm_gateway.incident.IncidentAnalyzerService;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysis;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalyzeRequest;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Sliding-window anomaly detector consuming UsageEvent records from Kafka (or admin simulations).
 * Detects ERROR_BURST, RATE_LIMIT_STORM, LATENCY_SPIKE, and COST_SPIKE events,
 * enforces per-type cooldown throttling, emits Micrometer counters, and auto-triggers
 * DigestJob + IncidentAnalyzerService when enabled.
 */
@Service
@Slf4j
public class AnomalyDetectionService {

    private static final int MAX_RETAINED_EVENTS = 5_000;
    private static final int MAX_RETAINED_ALERTS = 100;

    private final GatewayProperties gatewayProperties;
    private final DigestJob digestJob;
    private final IncidentAnalyzerService incidentAnalyzerService;
    private final UsageEventPublisher eventPublisher;
    private final MeterRegistry meterRegistry;

    private final Object lock = new Object();
    private final Deque<UsageEvent> events = new ArrayDeque<>();
    private final Deque<AnomalyAlert> alerts = new ArrayDeque<>();
    private final Map<AnomalyType, Instant> lastTriggeredByType = new EnumMap<>(AnomalyType.class);
    private Instant watermark = null;

    @Autowired
    public AnomalyDetectionService(GatewayProperties gatewayProperties,
                                   DigestJob digestJob,
                                   IncidentAnalyzerService incidentAnalyzerService,
                                   UsageEventPublisher eventPublisher,
                                   ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(gatewayProperties, digestJob, incidentAnalyzerService, eventPublisher,
                meterRegistryProvider.getIfAvailable());
    }

    public AnomalyDetectionService(GatewayProperties gatewayProperties,
                                   DigestJob digestJob,
                                   IncidentAnalyzerService incidentAnalyzerService,
                                   UsageEventPublisher eventPublisher,
                                   MeterRegistry meterRegistry) {
        this.gatewayProperties = gatewayProperties;
        this.digestJob = digestJob;
        this.incidentAnalyzerService = incidentAnalyzerService;
        this.eventPublisher = eventPublisher;
        this.meterRegistry = meterRegistry;
    }

    /**
     * Ingests a usage event into the sliding window and returns any newly raised alerts.
     */
    public List<AnomalyAlert> processEvent(UsageEvent event) {
        if (event == null) {
            return List.of();
        }
        Instant eventTs = event.timestamp() != null ? event.timestamp() : Instant.now();
        GatewayProperties.Kafka cfg = gatewayProperties.getKafka();
        long windowSec = Math.max(10, cfg.getWindowSeconds());

        List<CandidateAlert> candidates = new ArrayList<>();
        Instant alertTime;
        synchronized (lock) {
            // Event-time watermark: track newest observed timestamp so late/out-of-order events are dropped
            if (watermark == null || eventTs.isAfter(watermark)) {
                watermark = eventTs;
            }
            alertTime = watermark;
            Instant cutoff = watermark.minusSeconds(windowSec);
            if (!eventTs.isBefore(cutoff)) {
                events.addLast(event);
            }
            events.removeIf(e -> e.timestamp() != null && e.timestamp().isBefore(cutoff));
            while (events.size() > MAX_RETAINED_EVENTS) {
                events.removeFirst();
            }

            if (events.size() >= Math.max(1, cfg.getMinSamples())) {
                evaluateWindowLocked(watermark, cutoff, cfg, candidates);
            }
        }

        List<AnomalyAlert> raised = new ArrayList<>();
        for (CandidateAlert candidate : candidates) {
            IncidentAnalysis analysis = null;
            if (cfg.isAutoAnalyzeEnabled()) {
                analysis = triggerAutoAnalysis(candidate.windowStart(), candidate.windowEnd(), candidate.type());
            }

            AnomalyAlert alert = new AnomalyAlert(
                    UUID.randomUUID(),
                    candidate.type(),
                    candidate.severity(),
                    candidate.summary(),
                    candidate.provider(),
                    candidate.windowStart(),
                    candidate.windowEnd(),
                    alertTime,
                    candidate.sampleCount(),
                    candidate.metricValue(),
                    candidate.threshold(),
                    analysis
            );

            synchronized (lock) {
                alerts.addFirst(alert);
                while (alerts.size() > MAX_RETAINED_ALERTS) {
                    alerts.removeLast();
                }
            }

            if (meterRegistry != null) {
                meterRegistry.counter("gateway.anomaly.alerts", "type", alert.type().name()).increment();
            }
            if (eventPublisher != null) {
                eventPublisher.publishAnomalyAlert(alert);
            }
            log.warn("ANOMALY DETECTED type={} severity={} summary={}", alert.type(), alert.severity(), alert.summary());
            raised.add(alert);
        }
        return raised;
    }

    private void evaluateWindowLocked(Instant now,
                                      Instant cutoff,
                                      GatewayProperties.Kafka cfg,
                                      List<CandidateAlert> out) {
        int n = events.size();
        long err5xx = 0;
        long err429 = 0;
        long totalTokens = 0;
        List<Integer> latencies = new ArrayList<>(n);

        for (UsageEvent e : events) {
            if (e.statusCode() >= 500) err5xx++;
            if (e.statusCode() == 429) err429++;
            totalTokens += e.totalTokens();
            latencies.add(Math.max(0, e.latencyMs()));
        }

        String topProvider = events.stream()
                .filter(e -> e.providerId() != null)
                .collect(Collectors.groupingBy(UsageEvent::providerId, Collectors.counting()))
                .entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("unknown");

        double errorRate = (double) err5xx / n;
        double rateLimitRate = (double) err429 / n;
        latencies.sort(Comparator.naturalOrder());
        int p95Idx = Math.min(n - 1, (int) Math.ceil(n * 0.95) - 1);
        int p95LatencyMs = latencies.get(Math.max(0, p95Idx));

        Duration cooldown = Duration.ofSeconds(Math.max(1, cfg.getAutoAnalyzeCooldownSeconds()));

        if (errorRate >= cfg.getErrorRateThreshold() && canTrigger(AnomalyType.ERROR_BURST, now, cooldown)) {
            out.add(new CandidateAlert(
                    AnomalyType.ERROR_BURST, "critical", topProvider, cutoff, now, n,
                    errorRate, cfg.getErrorRateThreshold(),
                    String.format(Locale.ROOT, "5xx error rate %.1f%% exceeded %.1f%% across %d events (top provider=%s)",
                            errorRate * 100, cfg.getErrorRateThreshold() * 100, n, topProvider)
            ));
        }

        if (rateLimitRate >= cfg.getRateLimitThreshold() && canTrigger(AnomalyType.RATE_LIMIT_STORM, now, cooldown)) {
            out.add(new CandidateAlert(
                    AnomalyType.RATE_LIMIT_STORM, "warning", topProvider, cutoff, now, n,
                    rateLimitRate, cfg.getRateLimitThreshold(),
                    String.format(Locale.ROOT, "429 rate-limit ratio %.1f%% exceeded %.1f%% across %d events",
                            rateLimitRate * 100, cfg.getRateLimitThreshold() * 100, n)
            ));
        }

        if (p95LatencyMs >= cfg.getLatencyP95ThresholdMs() && canTrigger(AnomalyType.LATENCY_SPIKE, now, cooldown)) {
            out.add(new CandidateAlert(
                    AnomalyType.LATENCY_SPIKE, "warning", topProvider, cutoff, now, n,
                    p95LatencyMs, cfg.getLatencyP95ThresholdMs(),
                    String.format(Locale.ROOT, "p95 latency %dms exceeded %dms across %d events (top provider=%s)",
                            p95LatencyMs, cfg.getLatencyP95ThresholdMs(), n, topProvider)
            ));
        }

        if (totalTokens >= cfg.getCostSpikeTokensThreshold() && canTrigger(AnomalyType.COST_SPIKE, now, cooldown)) {
            out.add(new CandidateAlert(
                    AnomalyType.COST_SPIKE, "warning", topProvider, cutoff, now, n,
                    totalTokens, cfg.getCostSpikeTokensThreshold(),
                    String.format(Locale.ROOT, "Window token spend %d exceeded %d across %d events",
                            totalTokens, cfg.getCostSpikeTokensThreshold(), n)
            ));
        }
    }

    private boolean canTrigger(AnomalyType type, Instant now, Duration cooldown) {
        Instant last = lastTriggeredByType.get(type);
        if (last != null && Duration.between(last, now).compareTo(cooldown) < 0) {
            return false;
        }
        lastTriggeredByType.put(type, now);
        return true;
    }

    private IncidentAnalysis triggerAutoAnalysis(Instant from, Instant to, AnomalyType type) {
        if (incidentAnalyzerService == null) {
            return null;
        }
        try {
            if (digestJob != null) {
                digestJob.generateDigest(from, to);
            }
            return incidentAnalyzerService.analyze(new IncidentAnalyzeRequest(from, to, null, null));
        } catch (Exception e) {
            log.warn("Auto-triggered incident analysis failed for anomaly {}: {}", type, e.getMessage());
            return null;
        }
    }

    public List<AnomalyAlert> getRecentAlerts() {
        synchronized (lock) {
            return new ArrayList<>(alerts);
        }
    }

    public void clearAlerts() {
        synchronized (lock) {
            alerts.clear();
            events.clear();
            lastTriggeredByType.clear();
            watermark = null;
        }
    }

    private record CandidateAlert(AnomalyType type, String severity, String provider,
                                  Instant windowStart, Instant windowEnd, int sampleCount,
                                  double metricValue, double threshold, String summary) {}
}
