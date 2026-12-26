package com.gateway.llm_gateway.anomaly;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Kafka consumer listening on usage events topic when gateway.kafka.enabled=true.
 * Delegates sliding-window evaluation and auto-triggered incident analysis to AnomalyDetectionService.
 */
@Component
@ConditionalOnProperty(name = "gateway.kafka.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class UsageAnomalyKafkaConsumer {

    private final ObjectMapper objectMapper;
    private final AnomalyDetectionService anomalyDetectionService;

    @KafkaListener(
            topics = "${gateway.kafka.usage-topic:llm-gateway-usage-events}",
            groupId = "${gateway.kafka.consumer-group:llm-gateway-anomaly-detector}"
    )
    public void onUsageEvent(String payload) {
        try {
            UsageEvent event = objectMapper.readValue(payload, UsageEvent.class);
            anomalyDetectionService.processEvent(event);
        } catch (Exception e) {
            log.warn("Skipping malformed Kafka usage event: {}", e.getMessage());
        }
    }
}
