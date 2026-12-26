package com.gateway.llm_gateway.anomaly;

import com.gateway.llm_gateway.anomaly.AnomalyAlert.AnomalyType;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.incident.DigestJob;
import com.gateway.llm_gateway.incident.IncidentAnalyzerService;
import com.gateway.llm_gateway.incident.IncidentDtos.Citation;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysis;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AnomalyDetectionServiceTest {

    @Mock
    private DigestJob digestJob;

    @Mock
    private IncidentAnalyzerService analyzerService;

    @Mock
    private UsageEventPublisher eventPublisher;

    private SimpleMeterRegistry meterRegistry;
    private AnomalyDetectionService service;

    @BeforeEach
    void setUp() {
        GatewayProperties props = new GatewayProperties();
        props.getKafka().setMinSamples(5);
        props.getKafka().setWindowSeconds(60);
        props.getKafka().setErrorRateThreshold(0.40);
        props.getKafka().setRateLimitThreshold(0.40);
        props.getKafka().setLatencyP95ThresholdMs(2000);
        props.getKafka().setCostSpikeTokensThreshold(20_000L);
        props.getKafka().setAutoAnalyzeEnabled(true);
        props.getKafka().setAutoAnalyzeCooldownSeconds(120);

        meterRegistry = new SimpleMeterRegistry();
        service = new AnomalyDetectionService(props, digestJob, analyzerService, eventPublisher, meterRegistry);

        lenient().when(digestJob.generateDigest(any(), any())).thenReturn(Optional.of("digest:auto"));
        lenient().when(analyzerService.analyze(any())).thenReturn(new IncidentAnalysis(
                "Auto analysis",
                "Provider outage detected",
                "high",
                List.of(new Citation("metric", "llm_gateway_requests_total", "5xx burst")),
                List.of("Inspect health"),
                Instant.now().minusSeconds(60),
                Instant.now(),
                Instant.now()
        ));
    }

    @Test
    void detectsErrorBurstAutoTriggersAnalyzerAndAppliesCooldown() {
        Instant now = Instant.now();
        UUID tenant = UUID.randomUUID();
        List<AnomalyAlert> alerts = List.of();
        for (int i = 0; i < 6; i++) {
            alerts = service.processEvent(new UsageEvent(
                    tenant, "openai", "default-small", i < 4 ? 503 : 200,
                    false, 1, 100, 50, 200, i < 4 ? "SERVER_ERROR" : null, now.plusMillis(i)));
        }

        assertThat(service.getRecentAlerts()).hasSize(1);
        AnomalyAlert alert = service.getRecentAlerts().get(0);
        assertThat(alert.type()).isEqualTo(AnomalyType.ERROR_BURST);
        assertThat(alert.severity()).isEqualTo("critical");
        assertThat(alert.analysis()).isNotNull();
        assertThat(alert.analysis().probableCause()).contains("Provider outage");
        assertThat(meterRegistry.counter("gateway.anomaly.alerts", "type", "ERROR_BURST").count()).isEqualTo(1.0);

        verify(digestJob, times(1)).generateDigest(any(), any());
        verify(analyzerService, times(1)).analyze(any());
        verify(eventPublisher, times(1)).publishAnomalyAlert(any());

        // Subsequent event inside cooldown must not re-fire ERROR_BURST
        List<AnomalyAlert> suppressed = service.processEvent(new UsageEvent(
                tenant, "openai", "default-small", 503, false, 1, 100, 0, 200, "SERVER_ERROR", now.plusSeconds(5)));
        assertThat(suppressed).isEmpty();
        assertThat(alerts).isEmpty();
    }

    @Test
    void detectsRateLimitStormLatencySpikeAndCostSpike() {
        Instant now = Instant.now();
        UUID tenant = UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            service.processEvent(new UsageEvent(
                    tenant, "ollama", "default-large", 429, false, 0,
                    4000, 2000, 3500, "RATE_LIMITED", now.plusMillis(i)));
        }

        assertThat(service.getRecentAlerts())
                .extracting(AnomalyAlert::type)
                .containsExactlyInAnyOrder(
                        AnomalyType.RATE_LIMIT_STORM,
                        AnomalyType.LATENCY_SPIKE,
                        AnomalyType.COST_SPIKE
                );
    }
}
