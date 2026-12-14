package com.gateway.llm_gateway.controller;

import com.gateway.llm_gateway.auth.TenantContext;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatCompletionResponse;
import com.gateway.llm_gateway.entity.Tenant;
import com.gateway.llm_gateway.provider.MockProviderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/v1/chat")
@RequiredArgsConstructor
@Slf4j
public class ChatCompletionController {

    private final MockProviderService mockProviderService;

    @PostMapping("/completions")
    public ResponseEntity<ChatCompletionResponse> createChatCompletion(
            @Valid @RequestBody ChatCompletionRequest request) {

        Tenant currentTenant = TenantContext.getTenant();
        String tenantName = currentTenant != null ? currentTenant.getName() : "anonymous";
        log.info("Processing chat completion for tenant: {}, model: {}", tenantName, request.getModel());

        ChatCompletionResponse response = mockProviderService.generateMockCompletion(request);

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Request-Id", "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        headers.set("X-Cache", "MISS");
        headers.set("X-Gateway-Provider", "mock");
        headers.set("X-Gateway-Failovers", "0");
        if (currentTenant != null) {
            headers.set("X-RateLimit-Limit-Requests", String.valueOf(currentTenant.getRpmLimit()));
            headers.set("X-RateLimit-Remaining-Requests", String.valueOf(Math.max(0, currentTenant.getRpmLimit() - 1)));
            headers.set("X-RateLimit-Limit-Tokens", String.valueOf(currentTenant.getTpmLimit()));
        }

        return ResponseEntity.ok()
                .headers(headers)
                .body(response);
    }
}
