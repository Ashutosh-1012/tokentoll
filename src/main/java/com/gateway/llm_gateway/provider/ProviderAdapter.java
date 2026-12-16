package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Contract implemented by each LLM provider adapter (OpenAI, Ollama, Mock).
 */
public interface ProviderAdapter {

    String getProviderId();

    ChatCompletionResponse complete(ChatCompletionRequest request);

    void stream(ChatCompletionRequest request, SseEmitter emitter);

    boolean isHealthy();
}
