package com.gateway.llm_gateway.provider.ollama;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.gateway.llm_gateway.dto.ChatMessage;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * JSON request body for Ollama's /api/chat endpoint.
 *
 * OLLAMA vs OPENAI format differences:
 * - Ollama uses "options" nested object for temperature/top_p
 * - Ollama uses "stream": true/false at the top level (same as OpenAI)
 * - Ollama does NOT require an Authorization header
 */
@Data
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class OllamaRequest {

    private String model;
    private List<ChatMessage> messages;

    // Ollama nests generation params under "options"
    private Options options;
    private Boolean stream;

    @Data
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Options {
        private Double temperature;

        @JsonProperty("top_p")
        private Double topP;

        @JsonProperty("num_predict")  // Ollama's name for max_tokens
        private Integer numPredict;
    }
}
