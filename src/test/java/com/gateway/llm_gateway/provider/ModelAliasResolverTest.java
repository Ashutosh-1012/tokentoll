package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.config.GatewayProperties.ModelTarget;
import com.gateway.llm_gateway.entity.Provider;
import com.gateway.llm_gateway.repository.ProviderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ModelAliasResolverTest {

    @Mock
    private ProviderRepository providerRepository;

    private GatewayProperties properties;
    private ModelAliasResolver resolver;

    @BeforeEach
    void setUp() {
        properties = new GatewayProperties();
        properties.setModels(Map.of(
                "default-small", List.of(
                        new ModelTarget("openai", "gpt-4o-mini"),
                        new ModelTarget("ollama", "llama3.2"),
                        new ModelTarget("mock", "mock-small")
                )
        ));
        resolver = new ModelAliasResolver(properties, providerRepository);
    }

    @Test
    @DisplayName("Filters disabled providers and sorts by DB priority")
    void resolvesAndSortsByDbPriority() {
        when(providerRepository.findAll()).thenReturn(List.of(
                Provider.builder().id("openai").name("OpenAI").priority(1).enabled(false).baseUrl("https://api.openai.com").build(),
                Provider.builder().id("ollama").name("Ollama").priority(10).enabled(true).baseUrl("http://localhost:11434").build(),
                Provider.builder().id("mock").name("Mock").priority(5).enabled(true).baseUrl("internal").build()
        ));

        List<ModelTarget> result = resolver.resolveCandidates("default-small");

        assertEquals(2, result.size());
        assertEquals("mock", result.get(0).getProvider());
        assertEquals("ollama", result.get(1).getProvider());
    }

    @Test
    @DisplayName("Falls back to static alias order when database is unavailable")
    void fallsBackWhenDatabaseFails() {
        when(providerRepository.findAll()).thenThrow(new RuntimeException("DB connection refused"));

        List<ModelTarget> result = resolver.resolveCandidates("default-small");

        assertEquals(3, result.size());
        assertEquals("openai", result.get(0).getProvider());
        assertEquals("ollama", result.get(1).getProvider());
        assertEquals("mock", result.get(2).getProvider());
    }

    @Test
    @DisplayName("Infers provider for direct model names")
    void infersDirectModelTargets() {
        when(providerRepository.findAll()).thenReturn(List.of());

        List<ModelTarget> gptTargets = resolver.resolveCandidates("gpt-4o");
        assertEquals("openai", gptTargets.get(0).getProvider());
        assertEquals("gpt-4o", gptTargets.get(0).getModel());

        List<ModelTarget> mockTargets = resolver.resolveCandidates("mock-fast");
        assertEquals(1, mockTargets.size());
        assertEquals("mock", mockTargets.get(0).getProvider());
    }
}
