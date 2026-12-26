package com.gateway.llm_gateway.ratelimit;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.entity.Tenant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TokenEstimatorTest {

    private TokenEstimator estimator;

    @BeforeEach
    void setUp() {
        GatewayProperties properties = new GatewayProperties();
        properties.getRateLimit().setDefaultCompletionTokens(512);
        estimator = new TokenEstimator(properties);
    }

    @Test
    @DisplayName("Estimates prompt tokens + explicit max_tokens for pre-flight TPM reservation")
    void estimatesExplicitMaxTokens() {
        Tenant tenant = Tenant.builder().id(UUID.randomUUID()).name("acme").tpmLimit(40_000).build();
        ChatCompletionRequest req = ChatCompletionRequest.builder()
                .model("default-small")
                .maxTokens(200)
                .messages(List.of(ChatMessage.builder().role("user").content("Hello world!").build()))
                .build();

        int promptTokens = estimator.estimatePromptTokens(req);
        long reserved = estimator.estimateReservationTokens(req, tenant);

        assertTrue(promptTokens >= 5);
        assertEquals(promptTokens + 200L, reserved);
    }

    @Test
    @DisplayName("Caps default completion estimate at half of small tenant TPM limit when max_tokens is omitted")
    void capsDefaultCompletionForSmallTenant() {
        Tenant smallTenant = Tenant.builder().id(UUID.randomUUID()).name("tiny").tpmLimit(100).build();
        ChatCompletionRequest req = ChatCompletionRequest.builder()
                .model("default-small")
                .messages(List.of(ChatMessage.builder().role("user").content("Hi").build()))
                .build();

        int promptTokens = estimator.estimatePromptTokens(req);
        long reserved = estimator.estimateReservationTokens(req, smallTenant);

        assertEquals(promptTokens + 50L, reserved);
        assertTrue(reserved <= smallTenant.getTpmLimit());
    }

    @Test
    @DisplayName("Estimates streaming completion tokens from streamed character count")
    void estimatesStreamedChars() {
        assertEquals(0, estimator.estimateCompletionTokensFromChars(0));
        assertEquals(1, estimator.estimateCompletionTokensFromChars(3));
        assertEquals(5, estimator.estimateCompletionTokensFromChars(20));
    }
}
