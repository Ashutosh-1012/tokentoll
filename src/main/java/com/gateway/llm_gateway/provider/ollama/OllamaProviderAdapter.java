package com.gateway.llm_gateway.provider.ollama;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.dto.Choice;
import com.gateway.llm_gateway.dto.Usage;
import com.gateway.llm_gateway.provider.ProviderAdapter;
import com.gateway.llm_gateway.provider.ProviderException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.UUID;

/**
 * Adapter for a locally-running Ollama server (/api/chat).
 */
@Component
@Slf4j
public class OllamaProviderAdapter implements ProviderAdapter {

    private static final String PROVIDER_ID = "ollama";

    private final RestClient restClient;
    private final GatewayProperties properties;
    private final ObjectMapper objectMapper;

    public OllamaProviderAdapter(RestClient providerRestClient,
                                 GatewayProperties properties,
                                 ObjectMapper objectMapper) {
        this.restClient = providerRestClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getProviderId() {
        return PROVIDER_ID;
    }

    @Override
    public ChatCompletionResponse complete(ChatCompletionRequest request) {
        String baseUrl = properties.getProviders().getOllama().getBaseUrl();

        OllamaRequest ollamaRequest = OllamaRequest.builder()
                .model(resolveModel(request.getModel()))
                .messages(request.getMessages())
                .options(OllamaRequest.Options.builder()
                        .temperature(request.getTemperature())
                        .topP(request.getTopP())
                        .numPredict(request.getMaxTokens())
                        .build())
                .stream(false)
                .build();

        try {
            OllamaResponse ollamaResponse = restClient.post()
                    .uri(baseUrl + "/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ollamaRequest)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (req, resp) -> {
                        throw new ProviderException(PROVIDER_ID, resp.getStatusCode().value(),
                                "Ollama client error: " + resp.getStatusCode());
                    })
                    .onStatus(HttpStatusCode::is5xxServerError, (req, resp) -> {
                        throw new ProviderException(PROVIDER_ID, resp.getStatusCode().value(),
                                "Ollama server error: " + resp.getStatusCode());
                    })
                    .body(OllamaResponse.class);

            return mapToGatewayResponse(ollamaResponse, request.getModel());
        } catch (ProviderException e) {
            throw e;
        } catch (Exception e) {
            throw new ProviderException(PROVIDER_ID, 503,
                    "Ollama unreachable at " + baseUrl + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void stream(ChatCompletionRequest request, SseEmitter emitter) {
        String baseUrl = properties.getProviders().getOllama().getBaseUrl();

        OllamaRequest ollamaRequest = OllamaRequest.builder()
                .model(resolveModel(request.getModel()))
                .messages(request.getMessages())
                .options(OllamaRequest.Options.builder()
                        .temperature(request.getTemperature())
                        .topP(request.getTopP())
                        .numPredict(request.getMaxTokens())
                        .build())
                .stream(true)
                .build();

        try {
            restClient.post()
                    .uri(baseUrl + "/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ollamaRequest)
                    .exchange((req, resp) -> {
                        if (resp.getStatusCode().isError()) {
                            throw new ProviderException(PROVIDER_ID, resp.getStatusCode().value(),
                                    "Ollama streaming error: " + resp.getStatusCode());
                        }
                        processStreamResponse(resp.getBody(), emitter);
                        return null;
                    });
        } catch (ProviderException e) {
            emitter.completeWithError(e);
        } catch (Exception e) {
            emitter.completeWithError(
                    new ProviderException(PROVIDER_ID, 503, "Ollama stream failed: " + e.getMessage(), e));
        }
    }

    private void processStreamResponse(InputStream inputStream, SseEmitter emitter) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {

            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }

                OllamaResponse chunk = objectMapper.readValue(line, OllamaResponse.class);

                if (Boolean.TRUE.equals(chunk.getDone())) {
                    emitter.send(SseEmitter.event().data("[DONE]"));
                    emitter.complete();
                    return;
                }

                if (chunk.getMessage() != null && chunk.getMessage().getContent() != null) {
                    emitter.send(SseEmitter.event().data(chunk.getMessage().getContent()));
                }
            }
            emitter.complete();
        } catch (IOException ioEx) {
            log.info("Client disconnected during Ollama stream: {}", ioEx.getMessage());
            emitter.completeWithError(ioEx);
        }
    }

    @Override
    public boolean isHealthy() {
        try {
            restClient.get()
                    .uri(properties.getProviders().getOllama().getBaseUrl() + "/")
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (Exception e) {
            log.warn("Ollama health check failed: {}", e.getMessage());
            return false;
        }
    }

    private String resolveModel(String requestedModel) {
        return switch (requestedModel) {
            case "default-small" -> properties.getProviders().getOllama().getDefaultModel();
            case "default-large" -> "llama3.3";
            default -> requestedModel;
        };
    }

    private ChatCompletionResponse mapToGatewayResponse(OllamaResponse resp, String requestedModel) {
        ChatMessage assistantMessage = ChatMessage.builder()
                .role(resp.getMessage() != null ? resp.getMessage().getRole() : "assistant")
                .content(resp.getMessage() != null ? resp.getMessage().getContent() : "")
                .build();

        Choice choice = Choice.builder()
                .index(0)
                .message(assistantMessage)
                .finishReason("stop")
                .build();

        int promptTokens = resp.getPromptEvalCount() != null ? resp.getPromptEvalCount() : 0;
        int completionTokens = resp.getEvalCount() != null ? resp.getEvalCount() : 0;

        Usage usage = Usage.builder()
                .promptTokens(promptTokens)
                .completionTokens(completionTokens)
                .totalTokens(promptTokens + completionTokens)
                .build();

        return ChatCompletionResponse.builder()
                .id("chatcmpl-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24))
                .object("chat.completion")
                .created(Instant.now().getEpochSecond())
                .model(requestedModel)
                .choices(Collections.singletonList(choice))
                .usage(usage)
                .build();
    }
}
