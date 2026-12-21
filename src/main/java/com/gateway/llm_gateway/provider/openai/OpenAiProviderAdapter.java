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
import com.gateway.llm_gateway.provider.ProviderException.ErrorCategory;
import com.gateway.llm_gateway.provider.StreamTarget;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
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
import java.util.Collections;

/**
 * Adapter for OpenAI's /v1/chat/completions API.
 *
 * Phase 3 upgrades:
 * - Accepts explicit upstreamModel resolved by ModelAliasResolver.
 * - Extracts Retry-After header on 429 responses for provider backoff.
 * - Uses StreamTarget so pre-first-chunk errors propagate to ProviderRouter
 *   for transparent failover, while mid-stream errors emit an SSE error event.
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
    public ChatCompletionResponse complete(ChatCompletionRequest request, String upstreamModel) {
        String apiKey = properties.getProviders().getOpenai().getApiKey();
        String baseUrl = properties.getProviders().getOpenai().getBaseUrl();

        if (apiKey == null || apiKey.isBlank()) {
            throw new ProviderException(PROVIDER_ID, 401,
                    "OpenAI API key is not configured. Set OPENAI_API_KEY environment variable.",
                    ErrorCategory.AUTH_CONFIG, null, null);
        }

        OpenAiRequest openAiRequest = buildRequest(request, upstreamModel, false);

        try {
            OpenAiResponse openAiResponse = restClient.post()
                    .uri(baseUrl + "/v1/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(openAiRequest)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (req, resp) -> {
                        int code = resp.getStatusCode().value();
                        Integer retryAfter = parseRetryAfter(resp.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
                        throw new ProviderException(PROVIDER_ID, code,
                                "OpenAI returned HTTP " + code,
                                ProviderException.categorize(code), retryAfter, null);
                    })
                    .body(OpenAiResponse.class);

            if (openAiResponse == null || openAiResponse.getChoices() == null || openAiResponse.getChoices().isEmpty()) {
                throw new ProviderException(PROVIDER_ID, 502, "OpenAI returned empty response");
            }

            return mapToGatewayResponse(openAiResponse, request.getModel());

        } catch (ProviderException e) {
            throw e;
        } catch (Exception e) {
            throw mapTransportException(e);
        }
    }

    @Override
    public void stream(ChatCompletionRequest request, String upstreamModel, StreamTarget target) {
        String apiKey = properties.getProviders().getOpenai().getApiKey();
        String baseUrl = properties.getProviders().getOpenai().getBaseUrl();

        if (apiKey == null || apiKey.isBlank()) {
            throw new ProviderException(PROVIDER_ID, 401,
                    "OpenAI API key is not configured. Set OPENAI_API_KEY environment variable.",
                    ErrorCategory.AUTH_CONFIG, null, null);
        }

        OpenAiRequest openAiRequest = buildRequest(request, upstreamModel, true);

        try {
            restClient.post()
                    .uri(baseUrl + "/v1/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.TEXT_EVENT_STREAM)
                    .body(openAiRequest)
                    .exchange((req, resp) -> {
                        if (resp.getStatusCode().isError()) {
                            int code = resp.getStatusCode().value();
                            Integer retryAfter = parseRetryAfter(resp.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
                            throw new ProviderException(PROVIDER_ID, code,
                                    "OpenAI streaming error HTTP " + code,
                                    ProviderException.categorize(code), retryAfter, null);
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
            ProviderException mapped = mapTransportException(e);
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
                    log.info("Stopping OpenAI stream read: client disconnected");
                    return;
                }
                if (!line.startsWith(DATA_PREFIX)) {
                    continue;
                }

                String data = line.substring(DATA_PREFIX.length()).trim();
                if (DONE_SIGNAL.equals(data)) {
                    target.complete();
                    return;
                }

                try {
                    OpenAiResponse chunk = objectMapper.readValue(data, OpenAiResponse.class);
                    if (chunk.getUsage() != null) {
                        target.setReportedUsage(Usage.builder()
                                .promptTokens(chunk.getUsage().getPromptTokens())
                                .completionTokens(chunk.getUsage().getCompletionTokens())
                                .totalTokens(chunk.getUsage().getTotalTokens())
                                .build());
                    }
                    if (chunk.getChoices() == null || chunk.getChoices().isEmpty()) {
                        continue;
                    }
                    OpenAiResponse.OpenAiChoice choice = chunk.getChoices().get(0);
                    String delta = choice.getDelta() != null ? choice.getDelta().getContent() : null;
                    if (delta != null) {
                        target.sendChunk(delta);
                    }
                } catch (IOException ioEx) {
                    throw ioEx;
                } catch (Exception parseEx) {
                    log.warn("Could not parse OpenAI stream chunk: {}", data);
                }
            }
            target.complete();
        } catch (IOException ioEx) {
            if (target.isClientDisconnected()) {
                log.info("Client disconnected during OpenAI stream: {}", ioEx.getMessage());
                return;
            }
            if (target.hasSentFirstChunk()) {
                target.failMidStream("OpenAI stream interrupted: " + ioEx.getMessage());
            } else {
                throw new ProviderException(PROVIDER_ID, 502,
                        "OpenAI stream failed before first chunk: " + ioEx.getMessage(),
                        ErrorCategory.SERVER_ERROR, null, ioEx);
            }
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
            log.debug("OpenAI health check failed: {}", e.getMessage());
            return false;
        }
    }

    private OpenAiRequest buildRequest(ChatCompletionRequest request, String upstreamModel, boolean stream) {
        String model = (upstreamModel == null || upstreamModel.isBlank())
                ? properties.getProviders().getOpenai().getDefaultModel()
                : upstreamModel;
        return OpenAiRequest.builder()
                .model(model)
                .messages(request.getMessages())
                .temperature(request.getTemperature())
                .topP(request.getTopP())
                .maxTokens(request.getMaxTokens())
                .stream(stream)
                .user(request.getUser())
                .build();
    }

    private ProviderException mapTransportException(Exception e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof SocketTimeoutException) {
                return new ProviderException(PROVIDER_ID, 504,
                        "OpenAI request timed out: " + cause.getMessage(),
                        ErrorCategory.TIMEOUT, null, e);
            }
            cause = cause.getCause();
        }
        return new ProviderException(PROVIDER_ID, 503,
                "OpenAI unreachable: " + e.getMessage(),
                ErrorCategory.SERVER_ERROR, null, e);
    }

    private Integer parseRetryAfter(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(header.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private ChatCompletionResponse mapToGatewayResponse(OpenAiResponse resp, String requestedModel) {
        OpenAiResponse.OpenAiChoice first = resp.getChoices().get(0);
        Choice choice = Choice.builder()
                .index(first.getIndex())
                .message(ChatMessage.builder()
                        .role(first.getMessage().getRole())
                        .content(first.getMessage().getContent())
                        .build())
                .finishReason(first.getFinishReason())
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
