package com.gateway.llm_gateway.cache;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.gateway.llm_gateway.config.GatewayProperties;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates normalized 1536-dimensional embeddings for semantic cache lookups.
 *
 * Supports:
 * - "openai": calls OpenAI /v1/embeddings (text-embedding-3-small) with a strict 200ms timeout
 * - "ollama": calls Ollama /api/embeddings (zero-padded to 1536 dims if model outputs fewer)
 * - "local":  deterministic n-gram + token-salience projection for offline dev & evaluation
 * - "auto":   uses OpenAI when OPENAI_API_KEY is configured, otherwise "local"
 *
 * On any timeout or upstream error, returns Optional.empty() so callers treat it as a cache miss.
 */
@Component
@Slf4j
public class EmbeddingClient {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[a-z0-9_]+");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\b\\d+(?:\\.\\d+)?\\b");

    private final GatewayProperties gatewayProperties;
    private final RestClient embeddingRestClient;

    public EmbeddingClient(GatewayProperties gatewayProperties) {
        this.gatewayProperties = gatewayProperties;
        int timeoutMs = Math.max(50, gatewayProperties.getCache().getEmbeddingTimeoutMs());
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeoutMs);
        factory.setReadTimeout(timeoutMs);
        this.embeddingRestClient = RestClient.builder().requestFactory(factory).build();
    }

    public Optional<float[]> embed(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        String mode = resolveProviderMode();
        try {
            return switch (mode) {
                case "openai" -> embedOpenAi(text);
                case "ollama" -> embedOllama(text);
                case "local" -> Optional.of(embedLocal(text));
                default -> Optional.empty();
            };
        } catch (Exception e) {
            // Failure Scenario 10: embedding timeout or outage -> treat as cache miss
            log.warn("Embedding call failed (provider={}); treating as cache miss: {}", mode, e.getMessage());
            return Optional.empty();
        }
    }

    private String resolveProviderMode() {
        String configured = gatewayProperties.getCache().getEmbeddingProvider();
        if (configured == null || configured.isBlank() || "auto".equalsIgnoreCase(configured)) {
            String openaiKey = gatewayProperties.getProviders().getOpenai().getApiKey();
            return (openaiKey != null && !openaiKey.isBlank()) ? "openai" : "local";
        }
        return configured.trim().toLowerCase(Locale.ROOT);
    }

    private Optional<float[]> embedOpenAi(String text) {
        String apiKey = gatewayProperties.getProviders().getOpenai().getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return Optional.empty();
        }
        String baseUrl = gatewayProperties.getProviders().getOpenai().getBaseUrl();
        String model = gatewayProperties.getCache().getOpenaiEmbeddingModel();

        OpenAiEmbeddingResponse resp = embeddingRestClient.post()
                .uri(baseUrl + "/v1/embeddings")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("model", model, "input", text))
                .retrieve()
                .body(OpenAiEmbeddingResponse.class);

        if (resp == null || resp.getData() == null || resp.getData().isEmpty()
                || resp.getData().get(0).getEmbedding() == null) {
            return Optional.empty();
        }
        return Optional.of(normalizeToTargetDims(resp.getData().get(0).getEmbedding()));
    }

    private Optional<float[]> embedOllama(String text) {
        String baseUrl = gatewayProperties.getProviders().getOllama().getBaseUrl();
        String model = gatewayProperties.getCache().getOllamaEmbeddingModel();

        OllamaEmbeddingResponse resp = embeddingRestClient.post()
                .uri(baseUrl + "/api/embeddings")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("model", model, "prompt", text))
                .retrieve()
                .body(OllamaEmbeddingResponse.class);

        if (resp == null || resp.getEmbedding() == null || resp.getEmbedding().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(normalizeToTargetDims(resp.getEmbedding()));
    }

    /**
     * Deterministic 1536-dim feature-hashed embedding over normalized word unigrams,
     * word bigrams, character trigrams, and high-salience numeric/negation tokens.
     */
    public float[] embedLocal(String text) {
        int dims = Math.max(64, gatewayProperties.getCache().getEmbeddingDimensions());
        float[] vec = new float[dims];
        String lower = text.toLowerCase(Locale.ROOT).trim();

        List<String> tokens = new java.util.ArrayList<>();
        Matcher tokenMatcher = TOKEN_PATTERN.matcher(lower);
        while (tokenMatcher.find()) {
            tokens.add(tokenMatcher.group());
        }

        MessageDigest sha256 = newSha256();

        // Word unigrams & bigrams
        for (int i = 0; i < tokens.size(); i++) {
            String tok = tokens.get(i);
            double weight = isNegationOrModal(tok) ? 4.5 : 2.0;
            addHashedFeature(vec, sha256, "w:" + tok, weight);
            if (i + 1 < tokens.size()) {
                addHashedFeature(vec, sha256, "b:" + tok + "_" + tokens.get(i + 1), 2.5);
            }
        }

        // High-salience numeric tokens (prevents "2024" matching "2025" or "100" matching "200")
        Matcher numMatcher = NUMBER_PATTERN.matcher(lower);
        while (numMatcher.find()) {
            addHashedFeature(vec, sha256, "n:" + numMatcher.group(), 5.0);
        }

        // Character 4-grams for morphological similarity
        String compact = lower.replaceAll("\\s+", " ");
        for (int i = 0; i <= compact.length() - 4; i++) {
            addHashedFeature(vec, sha256, "c:" + compact.substring(i, i + 4), 0.75);
        }

        return l2Normalize(vec);
    }

    private boolean isNegationOrModal(String tok) {
        return switch (tok) {
            case "not", "no", "never", "without", "except", "dont", "cannot", "cant",
                 "wont", "isnt", "arent", "wasnt", "werent", "before", "after", "only" -> true;
            default -> false;
        };
    }

    private void addHashedFeature(float[] vec, MessageDigest digest, String feature, double weight) {
        digest.reset();
        byte[] hash = digest.digest(feature.getBytes(StandardCharsets.UTF_8));
        int idx = ((hash[0] & 0xFF) << 8 | (hash[1] & 0xFF)) % vec.length;
        int sign = (hash[2] & 1) == 0 ? 1 : -1;
        vec[idx] += (float) (sign * weight);
    }

    private MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private float[] normalizeToTargetDims(List<Double> raw) {
        int dims = gatewayProperties.getCache().getEmbeddingDimensions();
        float[] vec = new float[dims];
        int copyLen = Math.min(dims, raw.size());
        for (int i = 0; i < copyLen; i++) {
            vec[i] = raw.get(i).floatValue();
        }
        return l2Normalize(vec);
    }

    public static float[] l2Normalize(float[] vec) {
        double normSq = 0.0;
        for (float v : vec) {
            normSq += (double) v * v;
        }
        if (normSq <= 0.0) {
            return vec;
        }
        float invNorm = (float) (1.0 / Math.sqrt(normSq));
        for (int i = 0; i < vec.length; i++) {
            vec[i] *= invNorm;
        }
        return vec;
    }

    public static double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom == 0.0 ? 0.0 : dot / denom;
    }

    public static String toPgVectorLiteral(float[] vec) {
        StringBuilder sb = new StringBuilder(vec.length * 10);
        sb.append('[');
        for (int i = 0; i < vec.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format(Locale.ROOT, "%.6f", vec[i]));
        }
        sb.append(']');
        return sb.toString();
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class OpenAiEmbeddingResponse {
        private List<OpenAiEmbeddingData> data;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class OpenAiEmbeddingData {
        private List<Double> embedding;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class OllamaEmbeddingResponse {
        @JsonProperty("embedding")
        private List<Double> embedding;
    }
}
