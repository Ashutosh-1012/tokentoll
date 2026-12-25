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
 *   gateway.rate-limit.*  -> Redis token-bucket rate limiting and monthly budgets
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
    private RateLimit rateLimit = new RateLimit();
    private Cache cache = new Cache();
    private Incidents incidents = new Incidents();
    private Security security = new Security();
    private Retention retention = new Retention();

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

    @Data
    public static class RateLimit {
        private boolean enabled = true;
        private int maxRequestBytes = 1_048_576;
        private int defaultCompletionTokens = 512;
        private boolean redisFallbackEnabled = true;
        private double redisFallbackScale = 0.5;
        private long budgetFlushIntervalMs = 5000;
        private long budgetKeyTtlSeconds = 3_888_000L;
    }

    @Data
    public static class Cache {
        private boolean enabled = true;
        private double similarityThreshold = 0.95;
        private double maxTemperature = 0.3;
        private long ttlSeconds = 3600;
        private long lookupTimeoutMs = 150;
        private boolean piiGuardEnabled = true;
        private String embeddingProvider = "auto";
        private String openaiEmbeddingModel = "text-embedding-3-small";
        private String ollamaEmbeddingModel = "nomic-embed-text";
        private int embeddingTimeoutMs = 200;
        private int embeddingDimensions = 1536;
        private List<String> disabledTenants = List.of();
    }

    @Data
    public static class Incidents {
        private boolean enabled = true;
        private long digestIntervalMs = 300_000L; // 5 minutes
        private int digestWindowMinutes = 15;
        private String runbooksDir = "docs/runbooks";
        private boolean ingestRunbooksOnStartup = true;
        private int ragTopK = 5;
        private int maxContextChars = 8_000;
        private int maxWindowHours = 24;

        /**
         * LLM synthesis backend: "auto" (uses ProviderRouter when OpenAI key configured, else grounded local synthesis),
         * "router", or "local".
         */
        private String llmProvider = "auto";
        private String analyzerModel = "default-small";
        private String analyzerTenantName = "internal-analyzer";
    }

    @Data
    public static class Security {
        private int maxJsonNestingDepth = 32;
        private int maxFailedAuthPerMinute = 30;
    }

    @Data
    public static class Retention {
        private boolean enabled = true;
        private int requestLogsDays = 30;
        private int batchSize = 5000;
        private long cleanupIntervalMs = 600_000L; // 10 minutes
    }
}