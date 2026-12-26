package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Contract that every LLM provider adapter must implement.
 *
 * Phase 3 adds targetModel overloads so ModelAliasResolver can translate a
 * logical alias (e.g. "default-small") into a provider-specific model name
 * (e.g. "gpt-4o-mini" on OpenAI, "llama3.2" on Ollama) while returning the
 * original alias back to the client.
 */
public interface ProviderAdapter {

    /**
     * Returns the unique provider id: "openai", "ollama", "mock".
     * Must match the id column in the providers table.
     */
    String getProviderId();

    /**
     * Synchronous chat completion using an explicit upstream model name.
     */
    ChatCompletionResponse complete(ChatCompletionRequest request, String upstreamModel);

    /**
     * Convenience overload that uses request.getModel() directly.
     */
    default ChatCompletionResponse complete(ChatCompletionRequest request) {
        return complete(request, request.getModel());
    }

    /**
     * Streaming chat completion using StreamTarget (enforces pre-first-chunk failover).
     */
    void stream(ChatCompletionRequest request, String upstreamModel, StreamTarget target);

    /**
     * Legacy overload for direct SseEmitter streaming.
     */
    default void stream(ChatCompletionRequest request, SseEmitter emitter) {
        stream(request, request.getModel(), new StreamTarget(emitter));
    }

    /**
     * Health probe used by ProviderHealthChecker.
     */
    boolean isHealthy();
}
