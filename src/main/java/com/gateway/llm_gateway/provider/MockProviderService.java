package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.dto.Choice;
import com.gateway.llm_gateway.dto.Usage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.UUID;

/**
 * Mock provider implementing ProviderAdapter for local development and SSE streaming demos.
 */
@Component
@Slf4j
public class MockProviderService implements ProviderAdapter {

    private static final String PROVIDER_ID = "mock";

    @Override
    public String getProviderId() {
        return PROVIDER_ID;
    }

    @Override
    public ChatCompletionResponse complete(ChatCompletionRequest request) {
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
    public void stream(ChatCompletionRequest request, SseEmitter emitter) {
        String[] words = {"[MOCK]", " Streaming", " from", " gateway", " mock", " provider!"};
        try {
            for (String word : words) {
                emitter.send(SseEmitter.event().data(word));
                Thread.sleep(50);
            }
            emitter.send(SseEmitter.event().data("[DONE]"));
            emitter.complete();
        } catch (IOException e) {
            log.info("Client disconnected during mock stream");
            emitter.completeWithError(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            emitter.completeWithError(e);
        }
    }

    @Override
    public boolean isHealthy() {
        return true;
    }

    public ChatCompletionResponse generateMockCompletion(ChatCompletionRequest request) {
        return complete(request);
    }
}
