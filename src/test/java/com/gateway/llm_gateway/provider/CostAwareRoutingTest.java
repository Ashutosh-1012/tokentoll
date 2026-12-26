package com.gateway.llm_gateway.provider;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.config.GatewayProperties.ModelTarget;
import com.gateway.llm_gateway.entity.Provider;
import com.gateway.llm_gateway.repository.ProviderRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CostAwareRoutingTest {

    @Test
    void costStrategySortsEnabledCandidatesByLowestCombinedTokenCost() {
        GatewayProperties props = new GatewayProperties();
        props.getModels().put("default-small", List.of(
                new ModelTarget("openai", "gpt-4o-mini"),
                new ModelTarget("ollama", "llama3.2"),
                new ModelTarget("mock", "mock-small")
        ));

        ProviderRepository repo = mock(ProviderRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                Provider.builder().id("openai").name("OpenAI").priority(1).enabled(true)
                        .costPer1kInput(new BigDecimal("0.0015")).costPer1kOutput(new BigDecimal("0.0060")).build(),
                Provider.builder().id("ollama").name("Ollama").priority(2).enabled(true)
                        .costPer1kInput(new BigDecimal("0.0002")).costPer1kOutput(new BigDecimal("0.0002")).build(),
                Provider.builder().id("mock").name("Mock").priority(3).enabled(false)
                        .costPer1kInput(BigDecimal.ZERO).costPer1kOutput(BigDecimal.ZERO).build()
        ));

        ModelAliasResolver resolver = new ModelAliasResolver(props, repo);

        // Default priority order keeps openai first
        List<ModelTarget> byPriority = resolver.resolveCandidates("default-small", "priority");
        assertThat(byPriority).extracting(ModelTarget::getProvider).containsExactly("openai", "ollama");

        // Cost-aware order picks ollama first and skips disabled mock
        List<ModelTarget> byCost = resolver.resolveCandidates("default-small", "cost");
        assertThat(byCost).extracting(ModelTarget::getProvider).containsExactly("ollama", "openai");
    }
}
