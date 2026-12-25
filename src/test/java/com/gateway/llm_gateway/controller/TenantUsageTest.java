package com.gateway.llm_gateway.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.gateway.llm_gateway.auth.ApiKeyService;
import com.gateway.llm_gateway.logging.TenantUsageService;
import com.gateway.llm_gateway.logging.TenantUsageService.UsageBucket;
import com.gateway.llm_gateway.logging.TenantUsageService.UsageReport;
import com.gateway.llm_gateway.logging.TenantUsageService.UsageTotals;
import com.gateway.llm_gateway.repository.ApiKeyRepository;
import com.gateway.llm_gateway.repository.TenantRepository;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class TenantUsageTest {

    @Mock
    private TenantRepository tenantRepository;

    @Mock
    private ApiKeyRepository apiKeyRepository;

    @Mock
    private ApiKeyService apiKeyService;

    @Mock
    private TenantUsageService usageService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new AdminTenantController(tenantRepository, apiKeyRepository, apiKeyService, usageService))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void returnsUsageReportAndHandles404And400() throws Exception {
        UUID id = UUID.randomUUID();
        when(tenantRepository.existsById(id)).thenReturn(true);
        when(usageService.getUsageReport(eq(id), any(), any(), eq("hour")))
                .thenReturn(new UsageReport(
                        id,
                        Instant.parse("2026-12-20T00:00:00Z"),
                        Instant.parse("2026-12-20T06:00:00Z"),
                        new UsageTotals(42, 1200, 800, 0.5, 1, 0.0066),
                        List.of(new UsageBucket(Instant.parse("2026-12-20T01:00:00Z"), 42, 2000, 95))
                ));

        mockMvc.perform(get("/admin/tenants/{id}/usage", id)
                        .param("from", "2026-12-20T00:00:00Z")
                        .param("to", "2026-12-20T06:00:00Z")
                        .param("groupBy", "hour"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.requests").value(42))
                .andExpect(jsonPath("$.totals.cacheHitRatio").value(0.5))
                .andExpect(jsonPath("$.buckets[0].p95LatencyMs").value(95));

        UUID missing = UUID.randomUUID();
        when(tenantRepository.existsById(missing)).thenReturn(false);
        mockMvc.perform(get("/admin/tenants/{id}/usage", missing)
                        .param("from", "2026-12-20T00:00:00Z")
                        .param("to", "2026-12-20T06:00:00Z"))
                .andExpect(status().isNotFound());
    }
}
