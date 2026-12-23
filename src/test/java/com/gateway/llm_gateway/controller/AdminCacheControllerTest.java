package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.cache.SemanticCacheService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class AdminCacheControllerTest {

    @Mock
    private SemanticCacheService semanticCacheService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new AdminCacheController(semanticCacheService)).build();
    }

    @Test
    void purgeAllReturnsDeletedCount() throws Exception {
        when(semanticCacheService.purgeAll()).thenReturn(14);

        mockMvc.perform(delete("/admin/cache"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(14))
                .andExpect(jsonPath("$.scope").value("all"));

        verify(semanticCacheService).purgeAll();
    }

    @Test
    void purgeByTenantReturnsTenantScopedCount() throws Exception {
        UUID tenantId = UUID.randomUUID();
        when(semanticCacheService.purgeByTenant(tenantId)).thenReturn(4);

        mockMvc.perform(delete("/admin/cache").param("tenantId", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(4))
                .andExpect(jsonPath("$.scope").value("tenant"))
                .andExpect(jsonPath("$.tenantId").value(tenantId.toString()));

        verify(semanticCacheService).purgeByTenant(tenantId);
    }

    @Test
    void statsReturnsActiveEntriesAndTotalHits() throws Exception {
        when(semanticCacheService.getStats()).thenReturn(new SemanticCacheService.CacheStats(25L, 140L));

        mockMvc.perform(get("/admin/cache/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeEntries").value(25))
                .andExpect(jsonPath("$.totalHits").value(140));
    }
}
