package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.dto.Choice;
import com.gateway.llm_gateway.dto.Usage;
import com.gateway.llm_gateway.provider.ProviderException.ErrorCategory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Mock provider for local development, offline demos, and chaos testing.
 *
 * Phase 3 Chaos Mode:
 * Supports injecting configurable latency, transient errors (503, 504 timeout),
 * rate-limit errors (429 + Retry-After), mid-stream failures, and health toggles
 * so Failure Scenarios 1-6 and 13 can be tested deterministically without hitting
 * external LLM APIs.
 */
@Component
@Slf4j
public class MockProviderService implements ProviderAdapter {

    private static final String PROVIDER_ID = "mock";

    private final AtomicReference<ChaosRule> chaosRule = new AtomicReference<>(ChaosRule.none());
    private final AtomicInteger failureCounter = new AtomicInteger(0);

    @Override
    public String getProviderId() {
        return PROVIDER_ID;
    }

    @Override
    public ChatCompletionResponse complete(ChatCompletionRequest request, String upstreamModel) {
        applyChaosBeforeResponse();

        String userContent = request.getMessages().stream()
                .filter(m -> "user".equalsIgnoreCase(m.getRole()))
                .map(ChatMessage::getContent)
                .reduce((first, second) -> second)
                .orElse("(empty)");

        String mockAnswer = "[MOCK] Gateway received your message: '" + userContent + "'. Routing pipeline is active!";

        int promptTokens = Math.max(1, userContent.split("\\s+").length * 2);
        int completionTokens = Math.max(1, mockAnswer.split("\\s+").length * 2);

        Choice choice = Choice.builder()
                .index(0)
                .message(ChatMessage.builder().role("assistant").content(mockAnswer).build())
                .finishReason("stop")
                .build();

        return ChatCompletionResponse.builder()
                .id("chatcmpl-mock-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16))
                .object("chat.completion")
                .created(Instant.now().getEpochSecond())
                .model(request.getModel())
                .choices(Collections.singletonList(choice))
                .usage(Usage.builder()
                        .promptTokens(promptTokens)
                        .completionTokens(completionTokens)
                        .totalTokens(promptTokens + completionTokens)
                        .build())
                .build();
    }

    @Override
    public void stream(ChatCompletionRequest request, String upstreamModel, StreamTarget target) {
        ChaosRule rule = chaosRule.get();
        applyChaosBeforeResponse();

        String[] words = {"[MOCK]", " Streaming", " from", " gateway", " mock", " provider!", " ✓"};
        try {
            for (int i = 0; i < words.length; i++) {
                if (target.isClientDisconnected()) {
                    return;
                }
                if (rule.failMidStream() && i == 2) {
                    target.failMidStream("Simulated mid-stream failure after chunk 2");
                    return;
                }
                target.sendChunk(words[i]);
                Thread.sleep(25);
            }
            target.complete();
        } catch (IOException e) {
            log.info("Client disconnected during mock stream");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isHealthy() {
        return chaosRule.get().healthy();
    }

    public ChatCompletionResponse generateMockCompletion(ChatCompletionRequest request) {
        return complete(request, request.getModel());
    }

    public void configureChaos(ChaosRule rule) {
        failureCounter.set(0);
        chaosRule.set(rule != null ? rule : ChaosRule.none());
    }

    public void resetChaos() {
        failureCounter.set(0);
        chaosRule.set(ChaosRule.none());
    }

    private void applyChaosBeforeResponse() {
        ChaosRule rule = chaosRule.get();
        if (rule.latencyMs() > 0) {
            try {
                Thread.sleep(rule.latencyMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ProviderException(PROVIDER_ID, 504, "Mock call interrupted", ErrorCategory.TIMEOUT, null, e);
            }
        }
        if (rule.statusCodeToThrow() > 0) {
            int remaining = rule.maxFailCalls();
            if (remaining < 0 || failureCounter.incrementAndGet() <= remaining) {
                throw new ProviderException(
                        PROVIDER_ID,
                        rule.statusCodeToThrow(),
                        "Simulated chaos error HTTP " + rule.statusCodeToThrow(),
                        ProviderException.categorize(rule.statusCodeToThrow()),
                        rule.retryAfterSeconds(),
                        null
                );
            }
        }
    }

    /**
     * Chaos simulation parameters for testing failure scenarios 1-6 and 13.
     * maxFailCalls = -1 means fail every call; > 0 fails only the first N calls then succeeds.
     */
    public record ChaosRule(
            long latencyMs,
            int statusCodeToThrow,
            Integer retryAfterSeconds,
            int maxFailCalls,
            boolean failMidStream,
            boolean healthy
    ) {
        public static ChaosRule none() {
            return new ChaosRule(0, 0, null, 0, false, true);
        }
    }
}
