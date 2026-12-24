package com.gateway.llm_gateway.incident;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gateway.llm_gateway.cache.EmbeddingClient;
import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.dto.Choice;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysis;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysisException;
import com.gateway.llm_gateway.provider.ProviderRouter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IncidentAnalyzerServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private ProviderRouter providerRouter;

    private IncidentAnalyzerService service;

    @BeforeEach
    void setUp() {
        GatewayProperties props = new GatewayProperties();
        props.getCache().setEmbeddingProvider("local");
        props.getIncidents().setLlmProvider("router");
        service = new IncidentAnalyzerService(
                jdbcTemplate,
                new EmbeddingClient(props),
                new SensitiveDataRedactor(),
                props,
                new ObjectMapper(),
                providerRouter,
                null
        );
    }

    @Test
    void rejectsHallucinatedCitationAndRecoversOnSingleRetry() {
        String badJson = """
                {
                  "summary": "High 5xx errors",
                  "probableCause": "Provider outage",
                  "confidence": "high",
                  "evidence": [{"type":"runbook","reference":"docs/runbooks/does-not-exist.md#chunk-0","excerpt":"fake"}],
                  "recommendedActions": ["Check health"]
                }
                """;
        String goodJson = """
                ```json
                {
                  "summary": "High 5xx errors on openai",
                  "probableCause": "Provider outage on openai",
                  "confidence": "high",
                  "evidence": [
                    {"type":"metric","reference":"llm_gateway_requests_total","excerpt":"5xx=15"},
                    {"type":"runbook","reference":"docs/runbooks/provider-outage.md#chunk-0","excerpt":"5xx outage"}
                  ],
                  "recommendedActions": ["Inspect /admin/health/providers"]
                }
                ```
                """;

        when(providerRouter.route(any()))
                .thenReturn(new ProviderRouter.RouteResult<>(responseWith(badJson), "mock", 0))
                .thenReturn(new ProviderRouter.RouteResult<>(responseWith(goodJson), "mock", 0));

        Set<String> allowed = Set.of(
                "llm_gateway_requests_total",
                "docs/runbooks/provider-outage.md#chunk-0"
        );
        Instant to = Instant.now();
        Instant from = to.minus(15, ChronoUnit.MINUTES);

        IncidentAnalysis result = service.invokeRouterWithSingleRetry("prompt", allowed, from, to);

        assertThat(result.confidence()).isEqualTo("high");
        assertThat(result.evidence()).hasSize(2);
        verify(providerRouter, times(2)).route(any());
    }

    @Test
    void failsClosedAfterTwoInvalidLlmOutputs() {
        String badJson = """
                {"summary":"x","probableCause":"y","confidence":"certain","evidence":[],"recommendedActions":[]}
                """;
        when(providerRouter.route(any()))
                .thenReturn(new ProviderRouter.RouteResult<>(responseWith(badJson), "mock", 0));

        Instant to = Instant.now();
        assertThatThrownBy(() -> service.invokeRouterWithSingleRetry(
                "prompt", Set.of("llm_gateway_requests_total"), to.minus(5, ChronoUnit.MINUTES), to))
                .isInstanceOf(IncidentAnalysisException.class)
                .hasMessageContaining("failed after 2 attempts");

        verify(providerRouter, times(2)).route(any());
    }

    @Test
    void classifiesAllFourIncidentScenariosAccurately() {
        var outage = new IncidentDtos.WindowMetrics(100, 35, 0, 10, 55, 20, 400, "openai", "SERVER_ERROR", "openai=OPEN");
        var storm = new IncidentDtos.WindowMetrics(100, 0, 45, 5, 50, 0, 120, "mock", "RATE_LIMITED", "mock=CLOSED");
        var latency = new IncidentDtos.WindowMetrics(100, 0, 0, 20, 80, 0, 3500, "ollama", "TIMEOUT", "ollama=CLOSED");
        var cache = new IncidentDtos.WindowMetrics(100, 0, 0, 3, 97, 0, 180, "mock", "none", "mock=CLOSED");

        assertThat(service.classifyProbableCause(outage)).containsIgnoringCase("provider outage");
        assertThat(service.classifyProbableCause(storm)).containsIgnoringCase("rate-limit storm");
        assertThat(service.classifyProbableCause(latency)).containsIgnoringCase("latency spike");
        assertThat(service.classifyProbableCause(cache)).containsIgnoringCase("cache degradation");
    }

    private ChatCompletionResponse responseWith(String content) {
        return ChatCompletionResponse.builder()
                .id("chatcmpl-inc-1")
                .model("default-small")
                .choices(List.of(Choice.builder()
                        .index(0)
                        .message(ChatMessage.builder().role("assistant").content(content).build())
                        .finishReason("stop")
                        .build()))
                .build();
    }
}
