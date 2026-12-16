package com.gateway.llm_gateway.provider.openai;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.gateway.llm_gateway.dto.ChatMessage;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * JSON request body sent to OpenAI's /v1/chat/completions endpoint.
 *
 * WHY A SEPARATE DTO?
 * Our internal ChatCompletionRequest uses camelCase Java field names.
 * OpenAI's API needs snake_case JSON (max_tokens, top_p).
 * Jackson maps Java field names to JSON keys. Using @JsonProperty we control
 * exactly what goes into the request body.
 *
 * @JsonInclude(NON_NULL) ensures that optional fields (top_p, user) are simply
 * omitted from the JSON if they are null, rather than being sent as "null".
 */
@Data
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class OpenAiRequest {

    private String model;
    private List<ChatMessage> messages;
    private Double temperature;

    @JsonProperty("top_p")
    private Double topP;

    @JsonProperty("max_tokens")
    private Integer maxTokens;

    // stream:false for sync, stream:true for SSE
    private Boolean stream;

    // Optional: end-user identifier for OpenAI's abuse tracking
    private String user;
}
