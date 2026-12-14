package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.dto.Choice;
import com.gateway.llm_gateway.dto.Usage;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collections;
import java.util.UUID;

@Service
public class MockProviderService {

    public ChatCompletionResponse generateMockCompletion(ChatCompletionRequest request) {
        String userContent = request.getMessages().stream()
                .filter(m -> "user".equalsIgnoreCase(m.getRole()))
                .map(ChatMessage::getContent)
                .reduce((first, second) -> second)
                .orElse("Hello! How can I assist you today?");

        String mockAnswer = "Mock response: Received your prompt '" + userContent + "'. Gateway skeleton is active and routing successfully!";

        int promptTokens = Math.max(1, userContent.split("\\s+").length * 2);
        int completionTokens = Math.max(1, mockAnswer.split("\\s+").length * 2);

        ChatMessage replyMessage = ChatMessage.builder()
                .role("assistant")
                .content(mockAnswer)
                .build();

        Choice choice = Choice.builder()
                .index(0)
                .message(replyMessage)
                .finishReason("stop")
                .build();

        Usage usage = Usage.builder()
                .promptTokens(promptTokens)
                .completionTokens(completionTokens)
                .totalTokens(promptTokens + completionTokens)
                .build();

        return ChatCompletionResponse.builder()
                .id("chatcmpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24))
                .object("chat.completion")
                .created(Instant.now().getEpochSecond())
                .model(request.getModel())
                .choices(Collections.singletonList(choice))
                .usage(usage)
                .build();
    }
}
