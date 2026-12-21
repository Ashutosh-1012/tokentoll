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
import com.gateway.llm_gateway.provider.ProviderException.ErrorCategory;
import com.gateway.llm_gateway.provider.StreamTarget;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.UUID;

/**
 * Adapter for a locally-running Ollama server (/api/chat).
 *
 * Phase 3 upgrades:
 * - Accepts explicit upstreamModel from ModelAliasResolver.
 * - Uses StreamTarget to support pre-first-chunk failover and mid-stream termination.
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
    public ChatCompletionResponse complete(ChatCompletionRequest request, String upstreamModel) {
        String baseUrl = properties.getProviders().getOllama().getBaseUrl();
        OllamaRequest ollamaRequest = buildRequest(request, upstreamModel, false);

        try {
            OllamaResponse ollamaResponse = restClient.post()
                    .uri(baseUrl + "/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ollamaRequest)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (req, resp) -> {
                        int code = resp.getStatusCode().value();
                        throw new ProviderException(PROVIDER_ID, code,
                                "Ollama returned HTTP " + code,
                                ProviderException.categorize(code), null, null);
                    })
                    .body(OllamaResponse.class);

            if (ollamaResponse == null) {
                throw new ProviderException(PROVIDER_ID, 502, "Ollama returned empty response");
            }

            return mapToGatewayResponse(ollamaResponse, request.getModel());

        } catch (ProviderException e) {
            throw e;
        } catch (Exception e) {
            throw mapTransportException(baseUrl, e);
        }
    }

    @Override
    public void stream(ChatCompletionRequest request, String upstreamModel, StreamTarget target) {
        String baseUrl = properties.getProviders().getOllama().getBaseUrl();
        OllamaRequest ollamaRequest = buildRequest(request, upstreamModel, true);

        try {
            restClient.post()
                    .uri(baseUrl + "/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ollamaRequest)
                    .exchange((req, resp) -> {
                        if (resp.getStatusCode().isError()) {
                            int code = resp.getStatusCode().value();
                            throw new ProviderException(PROVIDER_ID, code,
                                    "Ollama streaming error HTTP " + code,
                                    ProviderException.categorize(code), null, null);
                        }
                        processStreamResponse(resp.getBody(), target);
                        return null;
                    });
        } catch (ProviderException e) {
            if (target.hasSentFirstChunk()) {
                target.failMidStream(e.getMessage());
                return;
            }
            throw e;
        } catch (Exception e) {
            ProviderException mapped = mapTransportException(baseUrl, e);
            if (target.hasSentFirstChunk()) {
                target.failMidStream(mapped.getMessage());
                return;
            }
            throw mapped;
        }
    }

    private void processStreamResponse(InputStream inputStream, StreamTarget target) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {

            String line;
            while ((line = reader.readLine()) != null) {
                if (target.isClientDisconnected()) {
                    log.info("Stopping Ollama stream read: client disconnected");
                    return;
                }
                if (line.isBlank()) {
                    continue;
                }

                OllamaResponse chunk;
                try {
                    chunk = objectMapper.readValue(line, OllamaResponse.class);
                } catch (Exception parseEx) {
                    log.warn("Could not parse Ollama stream chunk: {}", line);
                    continue;
                }

                if (Boolean.TRUE.equals(chunk.getDone())) {
                    if (chunk.getPromptEvalCount() != null || chunk.getEvalCount() != null) {
                        int prompt = chunk.getPromptEvalCount() != null ? chunk.getPromptEvalCount() : 0;
                        int completion = chunk.getEvalCount() != null ? chunk.getEvalCount() : 0;
                        target.setReportedUsage(Usage.builder()
                                .promptTokens(prompt)
                                .completionTokens(completion)
                                .totalTokens(prompt + completion)
                                .build());
                    }
                    target.complete();
                    return;
                }

                if (chunk.getMessage() != null && chunk.getMessage().getContent() != null) {
                    target.sendChunk(chunk.getMessage().getContent());
                }
            }
            target.complete();

        } catch (IOException ioEx) {
            if (target.isClientDisconnected()) {
                log.info("Client disconnected during Ollama stream: {}", ioEx.getMessage());
                return;
            }
            if (target.hasSentFirstChunk()) {
                target.failMidStream("Ollama stream interrupted: " + ioEx.getMessage());
            } else {
                throw new ProviderException(PROVIDER_ID, 502,
                        "Ollama stream failed before first chunk: " + ioEx.getMessage(),
                        ErrorCategory.SERVER_ERROR, null, ioEx);
            }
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
            log.debug("Ollama health check failed: {}", e.getMessage());
            return false;
        }
    }

    private OllamaRequest buildRequest(ChatCompletionRequest request, String upstreamModel, boolean stream) {
        String model = (upstreamModel == null || upstreamModel.isBlank())
                ? properties.getProviders().getOllama().getDefaultModel()
                : upstreamModel;
        return OllamaRequest.builder()
                .model(model)
                .messages(request.getMessages())
                .options(OllamaRequest.Options.builder()
                        .temperature(request.getTemperature())
                        .topP(request.getTopP())
                        .numPredict(request.getMaxTokens())
                        .build())
                .stream(stream)
                .build();
    }

    private ProviderException mapTransportException(String baseUrl, Exception e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof SocketTimeoutException) {
                return new ProviderException(PROVIDER_ID, 504,
                        "Ollama request timed out: " + cause.getMessage(),
                        ErrorCategory.TIMEOUT, null, e);
            }
            cause = cause.getCause();
        }
        return new ProviderException(PROVIDER_ID, 503,
                "Ollama unreachable at " + baseUrl + ": " + e.getMessage(),
                ErrorCategory.SERVER_ERROR, null, e);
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
