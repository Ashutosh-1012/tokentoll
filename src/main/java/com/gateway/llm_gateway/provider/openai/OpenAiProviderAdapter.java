package com.gateway.llm_gateway.provider.openai;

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
import org.springframework.http.HttpHeaders;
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
import java.util.Collections;

/**
 * Adapter for OpenAI's /v1/chat/completions endpoint (sync + SSE streaming).
 */
@Component
@Slf4j
public class OpenAiProviderAdapter implements ProviderAdapter {

    private static final String PROVIDER_ID = "openai";
    private static final String DATA_PREFIX = "data: ";
    private static final String DONE_SIGNAL = "[DONE]";

    private final RestClient restClient;
    private final GatewayProperties properties;
    private final ObjectMapper objectMapper;

    public OpenAiProviderAdapter(RestClient providerRestClient,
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
        String apiKey = properties.getProviders().getOpenai().getApiKey();
        String baseUrl = properties.getProviders().getOpenai().getBaseUrl();

        if (apiKey == null || apiKey.isBlank()) {
            throw new ProviderException(PROVIDER_ID, 401,
                    "OpenAI API key is not configured. Set OPENAI_API_KEY environment variable.");
        }

        OpenAiRequest openAiRequest = OpenAiRequest.builder()
                .model(resolveModel(request.getModel()))
                .messages(request.getMessages())
                .temperature(request.getTemperature())
                .topP(request.getTopP())
                .maxTokens(request.getMaxTokens())
                .stream(false)
                .user(request.getUser())
                .build();

        try {
            OpenAiResponse openAiResponse = restClient.post()
                    .uri(baseUrl + "/v1/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(openAiRequest)
                    .retrieve()
                    .onStatus(HttpStatusCode::is4xxClientError, (req, resp) -> {
                        throw new ProviderException(PROVIDER_ID, resp.getStatusCode().value(),
                                "OpenAI client error: " + resp.getStatusCode());
                    })
                    .onStatus(HttpStatusCode::is5xxServerError, (req, resp) -> {
                        throw new ProviderException(PROVIDER_ID, resp.getStatusCode().value(),
                                "OpenAI server error: " + resp.getStatusCode());
                    })
                    .body(OpenAiResponse.class);

            return mapToGatewayResponse(openAiResponse, request.getModel());
        } catch (ProviderException e) {
            throw e;
        } catch (Exception e) {
            throw new ProviderException(PROVIDER_ID, 503, "OpenAI unreachable: " + e.getMessage(), e);
        }
    }

    @Override
    public void stream(ChatCompletionRequest request, SseEmitter emitter) {
        String apiKey = properties.getProviders().getOpenai().getApiKey();
        String baseUrl = properties.getProviders().getOpenai().getBaseUrl();

        if (apiKey == null || apiKey.isBlank()) {
            emitter.completeWithError(new ProviderException(PROVIDER_ID, 401,
                    "OpenAI API key is not configured. Set OPENAI_API_KEY environment variable."));
            return;
        }

        OpenAiRequest openAiRequest = OpenAiRequest.builder()
                .model(resolveModel(request.getModel()))
                .messages(request.getMessages())
                .temperature(request.getTemperature())
                .topP(request.getTopP())
                .maxTokens(request.getMaxTokens())
                .stream(true)
                .user(request.getUser())
                .build();

        try {
            restClient.post()
                    .uri(baseUrl + "/v1/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    .body(openAiRequest)
                    .exchange((req, resp) -> {
                        if (resp.getStatusCode().isError()) {
                            throw new ProviderException(PROVIDER_ID, resp.getStatusCode().value(),
                                    "OpenAI streaming error: " + resp.getStatusCode());
                        }
                        processStreamResponse(resp.getBody(), emitter);
                        return null;
                    });
        } catch (ProviderException e) {
            emitter.completeWithError(e);
        } catch (Exception e) {
            emitter.completeWithError(
                    new ProviderException(PROVIDER_ID, 503, "OpenAI stream failed: " + e.getMessage(), e));
        }
    }

    private void processStreamResponse(InputStream inputStream, SseEmitter emitter) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {

            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith(DATA_PREFIX)) {
                    continue;
                }

                String data = line.substring(DATA_PREFIX.length()).trim();
                if (DONE_SIGNAL.equals(data)) {
                    emitter.send(SseEmitter.event().data("[DONE]"));
                    emitter.complete();
                    return;
                }

                try {
                    OpenAiResponse.OpenAiChoice choice = objectMapper
                            .readValue(data, OpenAiResponse.class)
                            .getChoices().get(0);
                    String delta = choice.getDelta() != null ? choice.getDelta().getContent() : null;
                    if (delta != null) {
                        emitter.send(SseEmitter.event().data(delta));
                    }
                } catch (IOException ioEx) {
                    throw ioEx;
                } catch (Exception parseEx) {
                    log.warn("Could not parse OpenAI stream chunk: {}", data);
                }
            }
            emitter.complete();
        } catch (IOException ioEx) {
            // Closing InputStream via try-with-resources aborts upstream HTTP call on client disconnect
            log.info("Client disconnected during OpenAI stream: {}", ioEx.getMessage());
            emitter.completeWithError(ioEx);
        }
    }

    @Override
    public boolean isHealthy() {
        try {
            String apiKey = properties.getProviders().getOpenai().getApiKey();
            if (apiKey == null || apiKey.isBlank()) {
                return false;
            }
            restClient.get()
                    .uri(properties.getProviders().getOpenai().getBaseUrl() + "/v1/models")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (Exception e) {
            log.warn("OpenAI health check failed: {}", e.getMessage());
            return false;
        }
    }

    private String resolveModel(String requestedModel) {
        return switch (requestedModel) {
            case "default-small" -> properties.getProviders().getOpenai().getDefaultModel();
            case "default-large" -> "gpt-4o";
            default -> requestedModel;
        };
    }

    private ChatCompletionResponse mapToGatewayResponse(OpenAiResponse resp, String requestedModel) {
        Choice choice = Choice.builder()
                .index(resp.getChoices().get(0).getIndex())
                .message(ChatMessage.builder()
                        .role(resp.getChoices().get(0).getMessage().getRole())
                        .content(resp.getChoices().get(0).getMessage().getContent())
                        .build())
                .finishReason(resp.getChoices().get(0).getFinishReason())
                .build();

        Usage usage = Usage.builder()
                .promptTokens(resp.getUsage() != null ? resp.getUsage().getPromptTokens() : 0)
                .completionTokens(resp.getUsage() != null ? resp.getUsage().getCompletionTokens() : 0)
                .totalTokens(resp.getUsage() != null ? resp.getUsage().getTotalTokens() : 0)
                .build();

        return ChatCompletionResponse.builder()
                .id(resp.getId())
                .object("chat.completion")
                .created(resp.getCreated())
                .model(requestedModel)
                .choices(Collections.singletonList(choice))
                .usage(usage)
                .build();
    }
}
