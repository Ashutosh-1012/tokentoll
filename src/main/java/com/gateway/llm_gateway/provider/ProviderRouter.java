package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

/**
 * Phase 2 priority-ordered router across registered ProviderAdapter beans.
 */
@Service
@Slf4j
public class ProviderRouter {

    private final List<ProviderAdapter> adapters;

    public ProviderRouter(List<ProviderAdapter> adapters) {
        this.adapters = adapters;
        log.info("ProviderRouter initialized with {} adapters: {}",
                adapters.size(),
                adapters.stream().map(ProviderAdapter::getProviderId).toList());
    }

    public RouteResult<ChatCompletionResponse> route(ChatCompletionRequest request) {
        int failovers = 0;
        ProviderException lastException = null;

        for (ProviderAdapter adapter : adapters) {
            try {
                log.info("Routing to provider: {}", adapter.getProviderId());
                ChatCompletionResponse response = adapter.complete(request);
                return new RouteResult<>(response, adapter.getProviderId(), failovers);
            } catch (ProviderException e) {
                lastException = e;
                if (!e.isRetryable()) {
                    throw e;
                }
                log.warn("Provider {} failed (status={}), trying next: {}",
                        e.getProviderName(), e.getStatusCode(), e.getMessage());
                failovers++;
            }
        }

        throw new ProviderException("all", 503,
                "All providers failed" + (lastException != null ? ": " + lastException.getMessage() : ""));
    }

    public RouteResult<Void> routeStream(ChatCompletionRequest request, SseEmitter emitter) {
        int failovers = 0;
        for (ProviderAdapter adapter : adapters) {
            try {
                log.info("Streaming via provider: {}", adapter.getProviderId());
                adapter.stream(request, emitter);
                return new RouteResult<>(null, adapter.getProviderId(), failovers);
            } catch (ProviderException e) {
                if (!e.isRetryable()) {
                    emitter.completeWithError(e);
                    return new RouteResult<>(null, adapter.getProviderId(), failovers);
                }
                failovers++;
            }
        }
        emitter.completeWithError(new ProviderException("all", 503, "All streaming providers failed"));
        return new RouteResult<>(null, "none", failovers);
    }

    public record RouteResult<T>(T response, String providerId, int failovers) {}
}
