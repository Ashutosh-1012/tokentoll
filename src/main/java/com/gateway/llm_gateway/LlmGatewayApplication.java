package com.gateway.llm_gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.TimeZone;

/**
 * Main Spring Boot application entry point.
 *
 * @EnableAsync: Activates Spring's @Async proxy support for background usage logging.
 * @EnableScheduling: Activates background @Scheduled jobs (e.g., ProviderHealthChecker).
 */
@SpringBootApplication
@EnableAsync
@EnableScheduling
public class LlmGatewayApplication {

    public static void main(String[] args) {
        // Windows JVM defaults to legacy "Asia/Calcutta" in IST, which PostgreSQL 16 Debian rejects
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(LlmGatewayApplication.class, args);
    }
}
