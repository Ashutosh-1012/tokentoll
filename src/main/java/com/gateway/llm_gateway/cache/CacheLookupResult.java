package com.gateway.llm_gateway.cache;

import com.gateway.llm_gateway.dto.ChatCompletionResponse;

/**
 * Outcome of a semantic cache lookup for a chat completion request.
 */
public record CacheLookupResult(
        CacheStatus status,
        ChatCompletionResponse response,
        Double similarity,
        String promptHash,
        float[] embedding
) {
    public enum CacheStatus {
        HIT,
        MISS,
        BYPASS
    }

    public static CacheLookupResult hit(ChatCompletionResponse response, double similarity) {
        return new CacheLookupResult(CacheStatus.HIT, response, similarity, null, null);
    }

    public static CacheLookupResult miss(String promptHash, float[] embedding) {
        return new CacheLookupResult(CacheStatus.MISS, null, null, promptHash, embedding);
    }

    public static CacheLookupResult bypass() {
        return new CacheLookupResult(CacheStatus.BYPASS, null, null, null, null);
    }

    public boolean isHit() {
        return status == CacheStatus.HIT;
    }
}
