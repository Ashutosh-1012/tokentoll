package com.gateway.llm_gateway.anomaly;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.config.GatewayProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

/**
 * Publishes UsageEvent and AnomalyAlert JSON payloads to Kafka when gateway.kafka.enabled=true.
 * Never throws or blocks request handling if Kafka is unavailable.
 */
@Service
@Slf4j
public class UsageEventPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final GatewayProperties gatewayProperties;

    @Autowired
    public UsageEventPublisher(ObjectProvider<KafkaTemplate<String, String>> kafkaTemplateProvider,
                               ObjectMapper objectMapper,
                               GatewayProperties gatewayProperties) {
        this(kafkaTemplateProvider.getIfAvailable(), objectMapper, gatewayProperties);
    }

    public UsageEventPublisher(KafkaTemplate<String, String> kafkaTemplate,
                               ObjectMapper objectMapper,
                               GatewayProperties gatewayProperties) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.gatewayProperties = gatewayProperties;
    }

    public void publishUsageEvent(UsageEvent event) {
        if (!gatewayProperties.getKafka().isEnabled() || kafkaTemplate == null || event == null) {
            return;
        }
        try {
            String key = event.tenantId() != null ? event.tenantId().toString() : "unknown";
            String payload = objectMapper.writeValueAsString(event);
            kafkaTemplate.send(gatewayProperties.getKafka().getUsageTopic(), key, payload);
        } catch (Exception e) {
            log.warn("Failed to publish usage event to Kafka: {}", e.getMessage());
        }
    }

    public void publishAnomalyAlert(AnomalyAlert alert) {
        if (!gatewayProperties.getKafka().isEnabled() || kafkaTemplate == null || alert == null) {
            return;
        }
        try {
            String payload = objectMapper.writeValueAsString(alert);
            kafkaTemplate.send(gatewayProperties.getKafka().getAnomalyTopic(), alert.type().name(), payload);
        } catch (Exception e) {
            log.warn("Failed to publish anomaly alert to Kafka: {}", e.getMessage());
        }
    }
}
