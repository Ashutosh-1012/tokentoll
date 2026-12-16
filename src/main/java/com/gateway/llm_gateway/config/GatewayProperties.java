package com.gateway.llm_gateway.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Typed configuration properties under the "gateway" prefix for upstream providers,
 * HTTP client timeouts, and admin authentication.
 */
@Component
@ConfigurationProperties(prefix = "gateway")
@Data
public class GatewayProperties {

    private Providers providers = new Providers();
    private Http http = new Http();
    private Admin admin = new Admin();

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
    public static class Admin {
        private String token = "lgk_admin_dev_token";
    }
}
