package com.gateway.llm_gateway.provider.ollama;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.gateway.llm_gateway.dto.ChatMessage;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Maps Ollama's /api/chat JSON response.
 *
 * OLLAMA RESPONSE FORMAT:
 * Non-streaming (stream:false) returns ONE JSON object:
 * {
 *   "model": "llama3.2",
 *   "message": { "role": "assistant", "content": "Hello!" },
 *   "done": true,
 *   "prompt_eval_count": 10,
 *   "eval_count": 15
 * }
 *
 * Streaming (stream:true) sends many JSON objects, one per line:
 * {"message":{"role":"assistant","content":"Hel"},"done":false}
 * {"message":{"role":"assistant","content":"lo"},"done":false}
 * {"done":true,"prompt_eval_count":10,"eval_count":15}
 *
 * Note: unlike OpenAI, Ollama uses "message" (not "choices" array).
 * Also uses "prompt_eval_count" and "eval_count" instead of token counts.
 */
@Data
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class OllamaResponse {

    private String model;
    private ChatMessage message;    // the assistant's reply (non-streaming) or delta (streaming)
    private Boolean done;

    @JsonProperty("prompt_eval_count")
    private Integer promptEvalCount;    // equivalent to prompt_tokens

    @JsonProperty("eval_count")
    private Integer evalCount;          // equivalent to completion_tokens
}
