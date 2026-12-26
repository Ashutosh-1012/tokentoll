package com.gateway.llm_gateway.provider.openai;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.gateway.llm_gateway.dto.ChatMessage;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Maps the JSON response from OpenAI's /v1/chat/completions.
 *
 * @JsonIgnoreProperties(ignoreUnknown = true) means if OpenAI adds new fields
 * in the future, Jackson will silently ignore them instead of throwing an error.
 * This is defensive and production-safe.
 *
 * FIELD MAPPING EXAMPLE:
 * {
 *   "id": "chatcmpl-abc",
 *   "object": "chat.completion",
 *   "created": 1699000000,
 *   "model": "gpt-4o-mini",
 *   "choices": [{
 *     "index": 0,
 *     "message": { "role": "assistant", "content": "Hello!" },
 *     "finish_reason": "stop"
 *   }],
 *   "usage": { "prompt_tokens": 10, "completion_tokens": 5, "total_tokens": 15 }
 * }
 */
@Data
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class OpenAiResponse {

    private String id;
    private String object;
    private long created;
    private String model;
    private List<OpenAiChoice> choices;
    private OpenAiUsage usage;

    @Data
    @NoArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class OpenAiChoice {
        private int index;
        private ChatMessage message;

        @JsonProperty("finish_reason")
        private String finishReason;

        // For streaming chunks, OpenAI uses "delta" instead of "message"
        private ChatMessage delta;
    }

    @Data
    @NoArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class OpenAiUsage {
        @JsonProperty("prompt_tokens")
        private int promptTokens;

        @JsonProperty("completion_tokens")
        private int completionTokens;

        @JsonProperty("total_tokens")
        private int totalTokens;
    }
}
