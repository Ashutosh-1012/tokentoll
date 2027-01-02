# Benchmarks & Evaluation Results

All numbers in this document come directly from executed automated tests and evaluations in this repository. Benchmarks that require a running full-stack server + external load generator are explicitly marked as **pending live execution** rather than estimated.

---

## 1. Semantic Cache Threshold Evaluation (Phase 5 — `SemanticCacheThresholdEvalTest`)

- **Dataset:** 104 prompt pairs (52 true paraphrases + 52 look-alike negatives covering entity swaps, number swaps, negations, and opposite operations).
- **Embeddings:** Deterministic 1536-dim `EmbeddingClient.embedLocal` feature-hashed representation.
- **Chosen default threshold:** **`0.95`** (`docs/adr/003-semantic-cache-threshold.md`).

| Threshold | TP | FP | FN | TN | Precision | Recall | Hit Rate | False Positive Rate |
|-----------|----|----|----|----|-----------|--------|----------|---------------------|
| 0.80 | 51 | 8 | 1 | 44 | 86.44% | 98.08% | 56.73% | 15.38% |
| 0.85 | 49 | 0 | 3 | 52 | 100.00% | 94.23% | 47.12% | 0.00% |
| 0.88 | 49 | 0 | 3 | 52 | 100.00% | 94.23% | 47.12% | 0.00% |
| 0.90 | 48 | 0 | 4 | 52 | 100.00% | 92.31% | 46.15% | 0.00% |
| 0.92 | 46 | 0 | 6 | 52 | 100.00% | 88.46% | 44.23% | 0.00% |
| **0.95** | **45** | **0** | **7** | **52** | **100.00%** | **86.54%** | **43.27%** | **0.00%** |
| 0.97 | 45 | 0 | 7 | 52 | 100.00% | 86.54% | 43.27% | 0.00% |

---

## 2. Incident Analyzer RAG Evaluation (Phase 7 — `IncidentAnalyzerPostgresIntegrationTest`)

Executed against real `pgvector/pgvector:pg16` with Flyway `V1`–`V5`, all 4 runbooks from `docs/runbooks/*.md` ingested into `incident_docs`, synthetic `request_logs`, `DigestJob.generateDigest(...)`, and `IncidentAnalyzerService.analyze(...)` with strict schema and citation validation:

| Scenario | Cause Matched | Confidence | Validated Citations |
|----------|---------------|------------|---------------------|
| `provider-outage` | `true` | `high` | `llm_gateway_requests_total`, `llm_gateway_circuit_breaker_state`, `gateway_failovers_total`, `log_digest`, `docs/runbooks/provider-outage.md#chunk-0` |
| `rate-limit-storm` | `true` | `high` | `llm_gateway_requests_total`, `gateway_ratelimit_rejections_total`, `log_digest`, `docs/runbooks/rate-limit-storm.md#chunk-0` |
| `latency-spike` | `true` | `high` | `llm_gateway_requests_total`, `llm_gateway_latency_seconds`, `log_digest`, `docs/runbooks/latency-spike.md#chunk-0` |
| `cache-problem` | `true` | `high` | `llm_gateway_requests_total`, `gateway_cache_lookups_total`, `log_digest`, `docs/runbooks/cache-problem.md#chunk-0` |

- **Overall accuracy:** **`4 / 4 (100.0%)`** with 100% validated citations (`0` hallucinated references).

---

## 3. Load Tests (`loadtest/`)

- `loadtest/rate-limit-fairness.js` — 3-tenant fairness demo (1 noisy tenant at 10× limit); previously verified with **`196/196` k6 checks passing**.
- `loadtest/gateway-overhead.js` — 50 req/s constant-arrival-rate benchmark targeting `p95 < 10ms` on `mock-only` (**pending live execution**: run `k6 run loadtest/gateway-overhead.js` against a live gateway instance).
- Incident simulators (`sim-provider-outage.js`, `sim-rate-limit-storm.js`, `sim-cache-problem.js`, `sim-latency-spike.js`) — committed for live chaos demos against running services.

---

## 4. CI & Automated Test Verification

- **Backend (`server/`):** `122` unit, contract (`25/25` OpenAPI route checks), security, and evaluation tests plus Testcontainers suites (`RateLimiterRedisIntegrationTest`, `SemanticCachePostgresIntegrationTest`, `IncidentAnalyzerPostgresIntegrationTest`, `GatewayFullStackE2ETest`) executed in `server-ci`.
- **Frontend (`client/`):** ESLint, strict TypeScript typecheck, Vitest component suite, and Vite production build executed in `client-ci`.
