package com.gateway.llm_gateway.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ChatCompletionRequest {

    @NotBlank(message = "model must not be blank")
    private String model;

    @NotEmpty(message = "messages must contain at least one item")
    @Size(max = 200, message = "messages must contain at most 200 items")
    @Valid
    private List<ChatMessage> messages;

    @DecimalMin(value = "0.0", message = "temperature must be >= 0")
    @DecimalMax(value = "2.0", message = "temperature must be <= 2")
    @Builder.Default
    private Double temperature = 1.0;

    @JsonProperty("top_p")
    @JsonAlias("topP")
    @DecimalMin(value = "0.0", message = "top_p must be >= 0")
    @DecimalMax(value = "1.0", message = "top_p must be <= 1")
    private Double topP;

    @JsonProperty("max_tokens")
    @JsonAlias("maxTokens")
    @Min(value = 1, message = "max_tokens must be >= 1")
    private Integer maxTokens;

    @Builder.Default
    private Boolean stream = false;

    @Size(max = 128, message = "user must be at most 128 characters")
    private String user;

    private List<Object> tools;

    @JsonProperty("tool_choice")
    @JsonAlias("toolChoice")
    private Object toolChoice;
}
