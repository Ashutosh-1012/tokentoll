package com.gateway.llm_gateway.cache;

import com.gateway.llm_gateway.config.GatewayProperties;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Evaluates semantic cache precision, recall, hit rate, and false-positive rate
 * across similarity thresholds using 104 prompt pairs (52 paraphrases + 52 look-alikes).
 */
class SemanticCacheThresholdEvalTest {

    record PromptPair(String queryA, String queryB, boolean shouldMatch, String category) {}

    private static final List<PromptPair> DATASET = List.of(
            // --- 52 True Paraphrase Pairs (shouldMatch = true) ---
            new PromptPair("What is the capital of France?", "what is the capital of france", true, "paraphrase"),
            new PromptPair("Explain how HTTP/2 multiplexing works.", "Explain how HTTP/2 multiplexing works", true, "paraphrase"),
            new PromptPair("Summarize the CAP theorem in distributed systems.", "Summarize the CAP theorem in distributed systems please.", true, "paraphrase"),
            new PromptPair("Write a SQL query to find duplicate emails in users table.", "Write a SQL query to find duplicate emails in the users table.", true, "paraphrase"),
            new PromptPair("How does PostgreSQL MVCC handle concurrent transactions?", "How does PostgreSQL MVCC handle concurrent transactions", true, "paraphrase"),
            new PromptPair("List 3 benefits of using Redis for rate limiting.", "List 3 benefits of using Redis for rate limiting!", true, "paraphrase"),
            new PromptPair("What is the difference between TCP and UDP?", "What is the difference between TCP and UDP", true, "paraphrase"),
            new PromptPair("Explain dependency injection in Spring Boot.", "Explain dependency injection in Spring Boot please.", true, "paraphrase"),
            new PromptPair("How do I configure connection pooling in HikariCP?", "How do I configure connection pooling in HikariCP", true, "paraphrase"),
            new PromptPair("What is an HNSW index in pgvector?", "What is an HNSW index in pgvector", true, "paraphrase"),
            new PromptPair("Explain circuit breaker pattern in microservices.", "Explain the circuit breaker pattern in microservices.", true, "paraphrase"),
            new PromptPair("How does consistent hashing distribute keys?", "How does consistent hashing distribute keys", true, "paraphrase"),
            new PromptPair("Give a concise overview of OAuth 2.0 client credentials flow.", "Give a concise overview of OAuth 2.0 client credentials flow", true, "paraphrase"),
            new PromptPair("What causes a 429 Too Many Requests response?", "What causes a 429 Too Many Requests response", true, "paraphrase"),
            new PromptPair("How do you implement exponential backoff with jitter?", "How do you implement exponential backoff with jitter", true, "paraphrase"),
            new PromptPair("Explain the role of Flyway database migrations.", "Explain the role of Flyway database migrations.", true, "paraphrase"),
            new PromptPair("What is a token bucket algorithm?", "What is the token bucket algorithm?", true, "paraphrase"),
            new PromptPair("How does sliding window log rate limiting work?", "How does sliding window log rate limiting work", true, "paraphrase"),
            new PromptPair("Compare REST and gRPC for internal service communication.", "Compare REST and gRPC for internal service communication", true, "paraphrase"),
            new PromptPair("Explain Java virtual threads in JDK 21.", "Explain Java virtual threads in JDK 21", true, "paraphrase"),
            new PromptPair("What is cosine similarity in vector search?", "What is cosine similarity in vector search", true, "paraphrase"),
            new PromptPair("How do you prevent SQL injection in JdbcTemplate?", "How do you prevent SQL injection in JdbcTemplate", true, "paraphrase"),
            new PromptPair("Describe the outbox pattern for reliable event publishing.", "Describe the outbox pattern for reliable event publishing", true, "paraphrase"),
            new PromptPair("What is idempotency in HTTP APIs?", "What is idempotency in HTTP APIs", true, "paraphrase"),
            new PromptPair("Explain read replicas vs sharding in Postgres.", "Explain read replicas vs sharding in Postgres", true, "paraphrase"),
            new PromptPair("How does TLS 1.3 reduce handshake latency?", "How does TLS 1.3 reduce handshake latency", true, "paraphrase"),
            new PromptPair("What are Server-Sent Events (SSE)?", "What are Server-Sent Events (SSE)", true, "paraphrase"),
            new PromptPair("Explain bulkhead isolation in Resilience4j.", "Explain bulkhead isolation in Resilience4j", true, "paraphrase"),
            new PromptPair("How do I hash API keys securely with SHA-256?", "How do I hash API keys securely with SHA-256", true, "paraphrase"),
            new PromptPair("What is Prometheus histogram quantile?", "What is Prometheus histogram quantile", true, "paraphrase"),
            new PromptPair("Explain Docker multi-stage builds.", "Explain Docker multi-stage builds", true, "paraphrase"),
            new PromptPair("What is the purpose of X-Request-Id header?", "What is the purpose of the X-Request-Id header?", true, "paraphrase"),
            new PromptPair("How do you tune JVM heap size in containers?", "How do you tune JVM heap size in containers", true, "paraphrase"),
            new PromptPair("Explain L2 normalization for embedding vectors.", "Explain L2 normalization for embedding vectors", true, "paraphrase"),
            new PromptPair("What is the difference between p95 and p99 latency?", "What is the difference between p95 and p99 latency", true, "paraphrase"),
            new PromptPair("How does Redis Lua scripting guarantee atomicity?", "How does Redis Lua scripting guarantee atomicity", true, "paraphrase"),
            new PromptPair("Explain JSONB indexing with GIN in PostgreSQL.", "Explain JSONB indexing with GIN in PostgreSQL", true, "paraphrase"),
            new PromptPair("What is graceful shutdown in Spring Boot?", "What is graceful shutdown in Spring Boot", true, "paraphrase"),
            new PromptPair("How do you test Redis scripts with Testcontainers?", "How do you test Redis scripts with Testcontainers", true, "paraphrase"),
            new PromptPair("Explain OpenTelemetry distributed tracing spans.", "Explain OpenTelemetry distributed tracing spans", true, "paraphrase"),
            new PromptPair("What is a dead letter queue?", "What is a dead letter queue", true, "paraphrase"),
            new PromptPair("How does B-tree indexing work in relational databases?", "How does B-tree indexing work in relational databases", true, "paraphrase"),
            new PromptPair("Explain the difference between authentication and authorization.", "Explain the difference between authentication and authorization", true, "paraphrase"),
            new PromptPair("What is CORS and why do browsers enforce it?", "What is CORS and why do browsers enforce it", true, "paraphrase"),
            new PromptPair("How do you mock RestClient in Spring Boot tests?", "How do you mock RestClient in Spring Boot tests", true, "paraphrase"),
            new PromptPair("Explain blue-green deployment strategy.", "Explain the blue-green deployment strategy.", true, "paraphrase"),
            new PromptPair("What is backpressure in reactive streams?", "What is backpressure in reactive streams", true, "paraphrase"),
            new PromptPair("How does Kafka partition consumer groups?", "How does Kafka partition consumer groups", true, "paraphrase"),
            new PromptPair("Explain optimistic locking with @Version in JPA.", "Explain optimistic locking with @Version in JPA", true, "paraphrase"),
            new PromptPair("What is a bloom filter used for?", "What is a bloom filter used for", true, "paraphrase"),
            new PromptPair("How do you rotate API keys without downtime?", "How do you rotate API keys without downtime", true, "paraphrase"),
            new PromptPair("Explain semantic caching for LLM gateways.", "Explain semantic caching for LLM gateways", true, "paraphrase"),

            // --- 52 Look-alike Negative Pairs (shouldMatch = false) ---
            new PromptPair("What is the capital of France?", "What is the capital of Germany?", false, "entity-swap"),
            new PromptPair("What is the capital of Japan?", "What is the capital of Spain?", false, "entity-swap"),
            new PromptPair("Explain Python 3.11 features.", "Explain Python 3.12 features.", false, "number-swap"),
            new PromptPair("What happened in Q1 2024 earnings?", "What happened in Q1 2025 earnings?", false, "number-swap"),
            new PromptPair("List 3 benefits of Redis.", "List 10 benefits of Redis.", false, "number-swap"),
            new PromptPair("Configure timeout to 200ms.", "Configure timeout to 500ms.", false, "number-swap"),
            new PromptPair("Should I use caching for PII?", "Should I not use caching for PII?", false, "negation"),
            new PromptPair("Enable TLS verification in production.", "Disable TLS verification in production.", false, "negation"),
            new PromptPair("Include weekends in SLA calculation.", "Exclude weekends in SLA calculation.", false, "negation"),
            new PromptPair("Allow anonymous access to /admin.", "Deny anonymous access to /admin.", false, "negation"),
            new PromptPair("How to sort an array ascending in Java?", "How to sort an array descending in Java?", false, "opposite"),
            new PromptPair("How to encrypt data with AES-256?", "How to decrypt data with AES-256?", false, "opposite"),
            new PromptPair("Write a Dockerfile for Java 21.", "Write a Dockerfile for Node 20.", false, "entity-swap"),
            new PromptPair("What is HTTP 401 Unauthorized?", "What is HTTP 403 Forbidden?", false, "number-swap"),
            new PromptPair("What is HTTP 502 Bad Gateway?", "What is HTTP 504 Gateway Timeout?", false, "number-swap"),
            new PromptPair("Explain PostgreSQL vacuum.", "Explain MySQL innodb.", false, "entity-swap"),
            new PromptPair("How to delete a branch in Git?", "How to create a branch in Git?", false, "opposite"),
            new PromptPair("Convert Celsius to Fahrenheit.", "Convert Fahrenheit to Celsius.", false, "opposite"),
            new PromptPair("What is the population of Tokyo?", "What is the population of London?", false, "entity-swap"),
            new PromptPair("Explain React useEffect hook.", "Explain React useMemo hook.", false, "entity-swap"),
            new PromptPair("Compare AWS S3 and EBS.", "Compare GCP GCS and Persistent Disk.", false, "entity-swap"),
            new PromptPair("How to start a systemd service?", "How to stop a systemd service?", false, "opposite"),
            new PromptPair("Explain Java 17 records.", "Explain Java 21 virtual threads.", false, "number-swap"),
            new PromptPair("Calculate 15% of 200.", "Calculate 25% of 200.", false, "number-swap"),
            new PromptPair("Summarize chapter 4 of the book.", "Summarize chapter 9 of the book.", false, "number-swap"),
            new PromptPair("What is the speed of light?", "What is the speed of sound?", false, "entity-swap"),
            new PromptPair("How to encode Base64 in Java?", "How to decode Base64 in Java?", false, "opposite"),
            new PromptPair("Explain Redis SETEX command.", "Explain Redis DEL command.", false, "entity-swap"),
            new PromptPair("What is the default port for Postgres?", "What is the default port for Redis?", false, "entity-swap"),
            new PromptPair("How to compress files with gzip?", "How to decompress files with gzip?", false, "opposite"),
            new PromptPair("Explain TCP three-way handshake.", "Explain TCP four-way teardown.", false, "opposite"),
            new PromptPair("What is O(n log n) sorting?", "What is O(n^2) sorting?", false, "entity-swap"),
            new PromptPair("Show Kubernetes pod logs.", "Delete Kubernetes pod.", false, "opposite"),
            new PromptPair("Explain REST POST semantics.", "Explain REST DELETE semantics.", false, "entity-swap"),
            new PromptPair("Configure 60 RPM rate limit.", "Configure 600 RPM rate limit.", false, "number-swap"),
            new PromptPair("Use vector(1536) in pgvector.", "Use vector(768) in pgvector.", false, "number-swap"),
            new PromptPair("Set similarity threshold to 0.95.", "Set similarity threshold to 0.80.", false, "number-swap"),
            new PromptPair("When to use INNER JOIN in SQL?", "When to use LEFT JOIN in SQL?", false, "entity-swap"),
            new PromptPair("Explain public key encryption.", "Explain symmetric key encryption.", false, "entity-swap"),
            new PromptPair("How to mount a Docker volume?", "How to remove a Docker volume?", false, "opposite"),
            new PromptPair("Return 200 OK on cache hit.", "Return 429 Too Many Requests on limit.", false, "number-swap"),
            new PromptPair("Write unit tests with JUnit 5.", "Write load tests with k6.", false, "entity-swap"),
            new PromptPair("Explain Git merge vs rebase.", "Explain Git fetch vs pull.", false, "entity-swap"),
            new PromptPair("What is SHA-256 hash length?", "What is MD5 hash length?", false, "entity-swap"),
            new PromptPair("Do cache deterministic responses.", "Do not cache deterministic responses.", false, "negation"),
            new PromptPair("Retry on 503 Service Unavailable.", "Never retry on 400 Bad Request.", false, "negation"),
            new PromptPair("Filter rows where active is true.", "Filter rows where active is false.", false, "opposite"),
            new PromptPair("Explain IPv4 subnetting.", "Explain IPv6 addressing.", false, "entity-swap"),
            new PromptPair("What is the melting point of iron?", "What is the boiling point of water?", false, "entity-swap"),
            new PromptPair("How to serialize JSON with Jackson?", "How to deserialize XML with Jackson?", false, "opposite"),
            new PromptPair("Check disk usage with df.", "Check memory usage with free.", false, "entity-swap"),
            new PromptPair("Set TTL to 3600 seconds.", "Set TTL to 60 seconds.", false, "number-swap")
    );

    @Test
    void evaluateThresholdsAcrossDataset() {
        assertThat(DATASET).hasSize(104);

        GatewayProperties props = new GatewayProperties();
        props.getCache().setEmbeddingProvider("local");
        EmbeddingClient client = new EmbeddingClient(props);

        double[] thresholds = {0.80, 0.85, 0.88, 0.90, 0.92, 0.95, 0.97};

        System.out.println("=== Semantic Cache Threshold Evaluation (N=" + DATASET.size() + ") ===");
        System.out.println("| Threshold | TP | FP | FN | TN | Precision | Recall | Hit Rate | False Positive Rate |");
        System.out.println("|-----------|----|----|----|----|-----------|--------|----------|---------------------|");

        int fpAt095 = -1;
        int tpAt095 = -1;

        for (double threshold : thresholds) {
            int tp = 0, fp = 0, fn = 0, tn = 0;
            for (PromptPair pair : DATASET) {
                float[] vA = client.embedLocal(pair.queryA());
                float[] vB = client.embedLocal(pair.queryB());
                double sim = EmbeddingClient.cosineSimilarity(vA, vB);
                boolean predictedMatch = sim >= threshold;
                if (pair.shouldMatch() && predictedMatch) tp++;
                else if (!pair.shouldMatch() && predictedMatch) fp++;
                else if (pair.shouldMatch() && !predictedMatch) fn++;
                else tn++;
            }
            double precision = (tp + fp) == 0 ? 1.0 : (double) tp / (tp + fp);
            double recall = (tp + fn) == 0 ? 0.0 : (double) tp / (tp + fn);
            double hitRate = (double) (tp + fp) / DATASET.size();
            double fpr = (fp + tn) == 0 ? 0.0 : (double) fp / (fp + tn);

            System.out.printf(Locale.ROOT,
                    "| %.2f | %2d | %2d | %2d | %2d | %.2f%% | %.2f%% | %.2f%% | %.2f%% |%n",
                    threshold, tp, fp, fn, tn,
                    precision * 100, recall * 100, hitRate * 100, fpr * 100);

            if (Math.abs(threshold - 0.95) < 1e-6) {
                fpAt095 = fp;
                tpAt095 = tp;
            }
        }

        // At 0.95, we must have zero false positives on look-alike negatives and strong paraphrase recall.
        assertThat(fpAt095).isZero();
        assertThat(tpAt095).isGreaterThanOrEqualTo(45);
    }
}
