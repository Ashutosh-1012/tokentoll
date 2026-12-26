package com.gateway.llm_gateway.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.gateway.llm_gateway.anomaly.AnomalyAlert;
import com.gateway.llm_gateway.anomaly.AnomalyAlert.AnomalyType;
import com.gateway.llm_gateway.anomaly.AnomalyDetectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminAnomalyControllerTest {

    @Mock
    private AnomalyDetectionService anomalyDetectionService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        mockMvc = MockMvcBuilders.standaloneSetup(new AdminAnomalyController(anomalyDetectionService))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void listSimulateAndClearEndpointsWork() throws Exception {
        AnomalyAlert alert = new AnomalyAlert(
                UUID.randomUUID(), AnomalyType.ERROR_BURST, "critical", "5xx spike",
                "openai", Instant.now().minusSeconds(60), Instant.now(), Instant.now(),
                12, 0.8, 0.2, null);

        when(anomalyDetectionService.getRecentAlerts()).thenReturn(List.of(alert));
        when(anomalyDetectionService.processEvent(any())).thenReturn(List.of());

        mockMvc.perform(get("/admin/anomalies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].type").value("ERROR_BURST"));

        mockMvc.perform(post("/admin/anomalies/simulate").param("type", "ERROR_BURST").param("count", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.simulatedType").value("ERROR_BURST"))
                .andExpect(jsonPath("$.eventsProcessed").value(5));

        mockMvc.perform(delete("/admin/anomalies"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("cleared"));

        verify(anomalyDetectionService).clearAlerts();
    }
}
