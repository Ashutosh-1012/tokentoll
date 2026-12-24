package com.gateway.llm_gateway.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.gateway.llm_gateway.incident.DigestJob;
import com.gateway.llm_gateway.incident.IncidentAnalyzerService;
import com.gateway.llm_gateway.incident.IncidentDtos.AskResponse;
import com.gateway.llm_gateway.incident.IncidentDtos.Citation;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysis;
import com.gateway.llm_gateway.incident.IncidentDtos.IncidentAnalysisException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminIncidentControllerTest {

    @Mock
    private IncidentAnalyzerService analyzerService;

    @Mock
    private DigestJob digestJob;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        mockMvc = MockMvcBuilders.standaloneSetup(new AdminIncidentController(analyzerService, digestJob))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void analyzeReturnsGroundedAnalysis() throws Exception {
        IncidentAnalysis analysis = new IncidentAnalysis(
                "OpenAI 5xx outage detected",
                "Provider outage on openai",
                "high",
                List.of(new Citation("metric", "llm_gateway_requests_total", "5xx=12")),
                List.of("Inspect GET /admin/health/providers"),
                Instant.parse("2026-12-20T10:00:00Z"),
                Instant.parse("2026-12-20T10:15:00Z"),
                Instant.parse("2026-12-20T10:15:05Z")
        );
        when(analyzerService.analyze(any())).thenReturn(analysis);

        mockMvc.perform(post("/admin/incidents/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"from\":\"2026-12-20T10:00:00Z\",\"to\":\"2026-12-20T10:15:00Z\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.confidence").value("high"))
                .andExpect(jsonPath("$.probableCause").value("Provider outage on openai"))
                .andExpect(jsonPath("$.evidence[0].reference").value("llm_gateway_requests_total"));
    }

    @Test
    void analyzeReturns400OnInvalidWindow() throws Exception {
        when(analyzerService.analyze(any()))
                .thenThrow(new IllegalArgumentException("'from' must be strictly before 'to'"));

        mockMvc.perform(post("/admin/incidents/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"from\":\"2026-12-20T11:00:00Z\",\"to\":\"2026-12-20T10:00:00Z\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.type").value("invalid_request"));
    }

    @Test
    void analyzeReturns503OnFailure() throws Exception {
        when(analyzerService.analyze(any()))
                .thenThrow(new IncidentAnalysisException("Citation validation failed"));

        mockMvc.perform(post("/admin/incidents/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"from\":\"2026-12-20T10:00:00Z\",\"to\":\"2026-12-20T10:15:00Z\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.type").value("analyzer_unavailable"));
    }

    @Test
    void askAndDigestEndpointsWork() throws Exception {
        when(analyzerService.ask(any())).thenReturn(new AskResponse(
                "Cache hit ratio is 5%.",
                List.of(new Citation("runbook", "docs/runbooks/cache-problem.md#chunk-0", "Low hit ratio"))
        ));
        when(digestJob.generateDigest(any(), any())).thenReturn(Optional.of("digest:123"));

        mockMvc.perform(post("/admin/incidents/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Why is cache hit ratio low?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.citations[0].type").value("runbook"));

        mockMvc.perform(post("/admin/incidents/digests/run"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(true))
                .andExpect(jsonPath("$.referenceId").value("digest:123"));
    }
}
