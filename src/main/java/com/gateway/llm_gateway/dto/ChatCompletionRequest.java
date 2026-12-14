package com.gateway.llm_gateway.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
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

    @NotNull
    private String model;

    @NotEmpty
    @Valid
    private List<ChatMessage> messages;

    @Builder.Default
    private Double temperature = 1.0;

    private Double topP;

    private Integer maxTokens;

    @Builder.Default
    private Boolean stream = false;

    private String user;
}
