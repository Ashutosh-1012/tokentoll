package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.config.GatewayProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * OpenAI-compatible model listing endpoint (GET /v1/models).
 * Authenticated by ApiKeyAuthenticationFilter (ROLE_TENANT).
 */
@RestController
@RequestMapping("/v1/models")
@RequiredArgsConstructor
public class ModelsController {

    private final GatewayProperties gatewayProperties;

    @GetMapping
    public ModelsListResponse listModels() {
        long created = Instant.EPOCH.getEpochSecond();
        Set<String> seen = new LinkedHashSet<>();
        List<ModelCard> data = new ArrayList<>();

        if (gatewayProperties.getModels() != null) {
            for (String alias : gatewayProperties.getModels().keySet()) {
                if (seen.add(alias)) {
                    data.add(new ModelCard(alias, "model", created, "llm-gateway"));
                }
            }
        }

        if (gatewayProperties.getCache() != null) {
            String embeddingModel = gatewayProperties.getCache().getOpenaiEmbeddingModel();
            if (embeddingModel != null && !embeddingModel.isBlank() && seen.add(embeddingModel)) {
                data.add(new ModelCard(embeddingModel, "model", created, "llm-gateway"));
            }
        }

        return new ModelsListResponse("list", data);
    }

    public record ModelCard(String id, String object, long created, String owned_by) {}

    public record ModelsListResponse(String object, List<ModelCard> data) {}
}
