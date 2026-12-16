package com.gateway.llm_gateway.config;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Typed configuration class for all gateway-specific settings.
 *
 * Binds properties under the "gateway" prefix:
 *   gateway.providers.*   -> upstream base URLs and credentials
 *   gateway.http.*        -> connect/read timeouts
 *   gateway.models.*      -> logical alias -> ordered list of (provider, model)
 *   gateway.resilience.*  -> circuit breaker, jittered retry, and bulkhead limits
 *   gateway.admin.*       -> admin plane authentication token
 */
@Component
@ConfigurationProperties(prefix = "gateway")
@Data
public class GatewayProperties {

    private Providers providers = new Providers();
    private Http http = new Http();
    private Map<String, List<ModelTarget>> models = new LinkedHashMap<>();
    private Resilience resilience = new Resilience();
    private Admin admin = new Admin();

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ModelTarget {
        private String provider;
        private String model;
    }

    @Data
    public static class Providers {
        private OpenAI openai = new OpenAI();
        private Ollama ollama = new Ollama();

        @Data
        public static class OpenAI {
            private String apiKey = "";
            private String baseUrl = "https://api.openai.com";
            private String defaultModel = "gpt-4o-mini";
        }

        @Data
        public static class Ollama {
            private String baseUrl = "http://localhost:11434";
            private String defaultModel = "llama3.2";
        }
    }

    @Data
    public static class Http {
        private int connectTimeoutMs = 5000;
        private int readTimeoutMs = 60000;
    }

    @Data
    public static class Resilience {
        private float failureRateThreshold = 50.0f;
        private int slidingWindowSize = 20;
        private int minimumNumberOfCalls = 5;
        private int waitDurationInOpenStateSeconds = 30;
        private int permittedCallsInHalfOpenState = 3;

        private int retryMaxAttempts = 2;
        private long retryWaitDurationMs = 150;
        private double retryJitterFactor = 0.5;

        private int bulkheadMaxConcurrentCalls = 50;
        private long bulkheadMaxWaitMs = 10;

        private long defaultRateLimitBackoffSeconds = 15;
        private long healthCheckIntervalMs = 30000;
    }

    @Data
    public static class Admin {
        private String token = "lgk_admin_dev_token";
    }
}
