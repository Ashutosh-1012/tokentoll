package com.gateway.llm_gateway.config;

import com.fasterxml.jackson.core.StreamReadConstraints;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Security hardening defaults for JSON deserialization (security-and-failure-scenarios.md A3).
 * Caps maximum JSON nesting depth to protect parser stacks against deeply nested payloads.
 */
@Configuration
public class SecurityHardeningConfig {

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer jsonNestingDepthCustomizer(GatewayProperties properties) {
        int maxDepth = Math.max(8, properties.getSecurity().getMaxJsonNestingDepth());
        return builder -> builder.postConfigurer(mapper ->
                mapper.getFactory().setStreamReadConstraints(
                        StreamReadConstraints.builder()
                                .maxNestingDepth(maxDepth)
                                .maxStringLength(2_000_000)
                                .build()
                ));
    }
}
