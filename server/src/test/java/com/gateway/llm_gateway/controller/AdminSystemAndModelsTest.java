package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.logging.TenantUsageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminSystemAndModelsTest {

    @Mock
    private TenantUsageService tenantUsageService;

    @Test
    void systemInfoReturnsLiveConfigAndLinks() throws Exception {
        GatewayProperties props = new GatewayProperties();
        props.getRouting().setStrategy("cost");
        props.setModels(Map.of(
                "default-small", List.of(new GatewayProperties.ModelTarget("mock", "mock-small")),
                "mock-only", List.of(new GatewayProperties.ModelTarget("mock", "mock-small"))
        ));
        props.getCache().setSimilarityThreshold(0.96);
        props.getKafka().setEnabled(true);

        AdminSystemController controller = new AdminSystemController(
                props, tenantUsageService, true, "http://grafana:3000", "http://prom:9090"
        );
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        mvc.perform(get("/admin/system/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.routingStrategy").value("cost"))
                .andExpect(jsonPath("$.cache.similarityThreshold").value(0.96))
                .andExpect(jsonPath("$.kafka.enabled").value(true))
                .andExpect(jsonPath("$.links.swaggerUrl").value("/swagger-ui.html"))
                .andExpect(jsonPath("$.links.grafanaUrl").value("http://grafana:3000"))
                .andExpect(jsonPath("$.links.prometheusUrl").value("http://prom:9090"));
    }

    @Test
    void globalUsageSummaryDelegatesToTenantUsageService() throws Exception {
        GatewayProperties props = new GatewayProperties();
        when(tenantUsageService.getGlobalUsageReport(any(Instant.class), any(Instant.class), eq("hour")))
                .thenReturn(new TenantUsageService.UsageReport(
                        null,
                        Instant.parse("2026-12-23T00:00:00Z"),
                        Instant.parse("2026-12-24T00:00:00Z"),
                        new TenantUsageService.UsageTotals(42, 1000, 2000, 0.25, 1, 0.12),
                        List.of()
                ));

        AdminSystemController controller = new AdminSystemController(
                props, tenantUsageService, false, "http://localhost:3000", "http://localhost:9090"
        );
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();

        mvc.perform(get("/admin/usage/summary").param("groupBy", "hour"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.requests").value(42))
                .andExpect(jsonPath("$.totals.cacheHitRatio").value(0.25))
                .andExpect(jsonPath("$.totals.estimatedCostUsd").value(0.12));
    }

    @Test
    void modelsControllerListsConfiguredAliasesAndEmbeddingModel() throws Exception {
        GatewayProperties props = new GatewayProperties();
        props.setModels(Map.of(
                "mock-only", List.of(new GatewayProperties.ModelTarget("mock", "mock-small"))
        ));
        props.getCache().setOpenaiEmbeddingModel("text-embedding-3-small");

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ModelsController(props)).build();

        mvc.perform(get("/v1/models"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.object").value("list"))
                .andExpect(jsonPath("$.data[0].id").value("mock-only"))
                .andExpect(jsonPath("$.data[1].id").value("text-embedding-3-small"));
    }
}
