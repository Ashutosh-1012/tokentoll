package com.gateway.llm_gateway.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * HTTP client configuration for provider adapter calls.
 *
 * WHY RestClient (not RestTemplate or WebClient)?
 * - RestTemplate is legacy; Spring recommends migrating away from it.
 * - WebClient is reactive (Flux/Mono); we chose virtual threads (MVC) in ADR 001,
 *   so WebClient would be out of place and add reactive complexity.
 * - RestClient (Spring 6+) is the modern, non-reactive HTTP client. It has a fluent
 *   builder API, good error handling, and works naturally with virtual threads because
 *   the blocking network I/O is pinned to a virtual thread (not a platform thread).
 *
 * TIMEOUT SETTINGS:
 * - connectTimeout: Time to establish the TCP connection. 5 seconds is generous.
 *   If the provider DNS doesn't resolve or the host is firewalled, we fail fast.
 * - readTimeout: Time to receive the FIRST byte of the response. For LLMs this
 *   can be 20-60s when the model is "warming up" or under heavy load.
 *   For streaming, only the first byte delay matters; subsequent chunks come fast.
 */
@Configuration
@RequiredArgsConstructor
public class RestClientConfig {

    private final GatewayProperties gatewayProperties;

    @Bean
    public RestClient providerRestClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(gatewayProperties.getHttp().getConnectTimeoutMs());
        factory.setReadTimeout(gatewayProperties.getHttp().getReadTimeoutMs());

        return RestClient.builder()
                .requestFactory(factory)
                .build();
    }
}
