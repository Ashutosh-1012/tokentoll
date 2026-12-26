package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.auth.TenantContext;
import com.gateway.llm_gateway.cache.EmbeddingClient;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.logging.AsyncUsageLogger;
import com.gateway.llm_gateway.ratelimit.RateLimiterService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class EmbeddingsControllerTest {

    @Mock
    private EmbeddingClient embeddingClient;

    @Mock
    private RateLimiterService rateLimiterService;

    @Mock
    private AsyncUsageLogger asyncUsageLogger;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        TenantContext.setTenant(Tenant.builder().id(UUID.randomUUID()).name("acme").build());
        mockMvc = MockMvcBuilders.standaloneSetup(
                new EmbeddingsController(embeddingClient, rateLimiterService, asyncUsageLogger)).build();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void embedsSingleAndBatchInputs() throws Exception {
        when(embeddingClient.embed(anyString())).thenReturn(Optional.of(new float[]{0.1f, 0.2f, 0.3f}));

        mockMvc.perform(post("/v1/embeddings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"model\":\"text-embedding-3-small\",\"input\":\"hello world\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.object").value("list"))
                .andExpect(jsonPath("$.model").value("text-embedding-3-small"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].object").value("embedding"))
                .andExpect(jsonPath("$.usage.prompt_tokens").value(3));

        mockMvc.perform(post("/v1/embeddings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"model\":\"text-embedding-3-small\",\"input\":[\"one\",\"two\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[1].index").value(1));
    }

    @Test
    void returns400ForEmptyInputAnd503WhenEmbeddingUnavailable() throws Exception {
        mockMvc.perform(post("/v1/embeddings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"model\":\"text-embedding-3-small\",\"input\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.type").value("invalid_request"));

        when(embeddingClient.embed(anyString())).thenReturn(Optional.empty());
        mockMvc.perform(post("/v1/embeddings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"model\":\"text-embedding-3-small\",\"input\":\"hello\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.type").value("provider_unavailable"));
    }
}
