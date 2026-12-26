package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class MockProviderServiceTest {

    private MockProviderService mockProviderService;

    @BeforeEach
    void setUp() {
        mockProviderService = new MockProviderService();
    }

    @Test
    @DisplayName("Should generate valid mock completion compliant with OpenAI schema")
    void generateMockCompletion() {
        ChatCompletionRequest request = ChatCompletionRequest.builder()
                .model("default-small")
                .messages(Collections.singletonList(
                        ChatMessage.builder()
                                .role("user")
                                .content("Hello gateway!")
                                .build()
                ))
                .build();

        ChatCompletionResponse response = mockProviderService.generateMockCompletion(request);

        assertNotNull(response);
        assertNotNull(response.getId());
        assertTrue(response.getId().startsWith("chatcmpl-"));
        assertEquals("chat.completion", response.getObject());
        assertEquals("default-small", response.getModel());
        assertFalse(response.getChoices().isEmpty());
        assertEquals("assistant", response.getChoices().get(0).getMessage().getRole());
        assertTrue(response.getChoices().get(0).getMessage().getContent().contains("Hello gateway!"));
        assertNotNull(response.getUsage());
        assertTrue(response.getUsage().getTotalTokens() > 0);
    }
}
