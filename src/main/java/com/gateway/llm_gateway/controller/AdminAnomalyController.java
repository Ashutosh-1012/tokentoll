package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.anomaly.AnomalyAlert;
import com.gateway.llm_gateway.anomaly.AnomalyDetectionService;
import com.gateway.llm_gateway.anomaly.UsageEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Operator endpoints for inspecting real-time Kafka anomaly alerts and their
 * auto-triggered RAG incident analyses. Protected by ROLE_ADMIN (/admin/**).
 */
@RestController
@RequestMapping("/admin/anomalies")
@RequiredArgsConstructor
@Slf4j
public class AdminAnomalyController {

    private final AnomalyDetectionService anomalyDetectionService;

    @GetMapping
    public List<AnomalyAlert> listAlerts() {
        return anomalyDetectionService.getRecentAlerts();
    }

    /**
     * Injects a synthetic burst of usage events into AnomalyDetectionService so operators
     * can demo anomaly detection + auto-triggered incident analysis without external Kafka traffic.
     */
    @PostMapping("/simulate")
    public ResponseEntity<Map<String, Object>> simulateAnomaly(
            @RequestParam(defaultValue = "ERROR_BURST") String type,
            @RequestParam(defaultValue = "12") int count) {
        int bounded = Math.max(1, Math.min(count, 100));
        UUID tenantId = UUID.randomUUID();
        Instant now = Instant.now();
        List<AnomalyAlert> raised = new ArrayList<>();

        for (int i = 0; i < bounded; i++) {
            UsageEvent event = switch (type.toUpperCase()) {
                case "RATE_LIMIT_STORM" -> new UsageEvent(
                        tenantId, "mock", "default-small", 429, false, 0,
                        100, 0, 20, "RATE_LIMITED", now);
                case "LATENCY_SPIKE" -> new UsageEvent(
                        tenantId, "ollama", "default-small", 200, false, 0,
                        200, 300, 3500, "TIMEOUT", now);
                case "COST_SPIKE" -> new UsageEvent(
                        tenantId, "openai", "default-large", 200, false, 0,
                        4000, 2000, 450, null, now);
                default -> new UsageEvent(
                        tenantId, "openai", "default-small", 503, false, 1,
                        100, 0, 320, "SERVER_ERROR", now);
            };
            raised.addAll(anomalyDetectionService.processEvent(event));
        }

        log.info("AUDIT action=anomaly.simulate type={} events={} alertsRaised={}",
                type, bounded, raised.size());
        return ResponseEntity.ok(Map.of(
                "simulatedType", type.toUpperCase(),
                "eventsProcessed", bounded,
                "alertsRaised", raised
        ));
    }

    @DeleteMapping
    public ResponseEntity<Map<String, String>> clearAlerts() {
        anomalyDetectionService.clearAlerts();
        log.info("AUDIT action=anomaly.clear");
        return ResponseEntity.ok(Map.of("status", "cleared"));
    }
}
