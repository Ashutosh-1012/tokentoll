package com.gateway.llm_gateway.ratelimit;

import com.gateway.llm_gateway.config.GatewayProperties;
import com.gateway.llm_gateway.dto.ChatCompletionRequest;
import com.gateway.llm_gateway.dto.ChatMessage;
import com.gateway.llm_gateway.entity.Tenant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Estimates token counts for pre-flight TPM rate-limit reservations and
 * fallback streaming accounting when a provider omits explicit usage counts.
 *
 * Heuristic: ~4 characters per token (standard cl100k approximation) plus
 * per-message framing overhead so short prompts are never underestimated to 0.
 */
@Component
@RequiredArgsConstructor
public class TokenEstimator {

    private final GatewayProperties gatewayProperties;

    /**
     * Estimates input prompt tokens from the request messages.
     */
    public int estimatePromptTokens(ChatCompletionRequest request) {
        if (request == null || request.getMessages() == null || request.getMessages().isEmpty()) {
            return 1;
        }
        int totalTokens = 2; // assistant reply primer
        for (ChatMessage msg : request.getMessages()) {
            totalTokens += 4; // role/message framing
            if (msg.getRole() != null) {
                totalTokens += Math.max(1, (msg.getRole().length() + 3) / 4);
            }
            if (msg.getContent() != null) {
                totalTokens += (msg.getContent().length() + 3) / 4;
            }
        }
        return Math.max(1, totalTokens);
    }

    /**
     * Estimates total tokens (prompt + max completion) to reserve up front in the TPM bucket.
     * Uses explicit max_tokens when provided; otherwise uses the configured default capped at
     * half of the tenant's TPM limit so tiny test/free-tier budgets remain usable without max_tokens.
     */
    public long estimateReservationTokens(ChatCompletionRequest request, Tenant tenant) {
        int promptTokens = estimatePromptTokens(request);
        int completionReserve;
        if (request != null && request.getMaxTokens() != null && request.getMaxTokens() > 0) {
            completionReserve = request.getMaxTokens();
        } else {
            int defaultCompletion = Math.max(1, gatewayProperties.getRateLimit().getDefaultCompletionTokens());
            int tpmLimit = tenant != null && tenant.getTpmLimit() != null ? tenant.getTpmLimit() : defaultCompletion * 2;
            completionReserve = Math.min(defaultCompletion, Math.max(1, tpmLimit / 2));
        }
        return (long) promptTokens + completionReserve;
    }

    /**
     * Estimates completion tokens from raw streamed character count when the
     * upstream SSE stream did not return a usage payload.
     */
    public int estimateCompletionTokensFromChars(int outputChars) {
        if (outputChars <= 0) {
            return 0;
        }
        return Math.max(1, (outputChars + 3) / 4);
    }
}
