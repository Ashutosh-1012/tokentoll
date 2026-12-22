# ADR-003: Semantic Cache Cosine Similarity Threshold (`0.95`)

- **Status:** Accepted
- **Date:** 2026-12-20
- **Component:** `SemanticCacheService`, `EmbeddingClient`, `GatewayProperties.Cache`

## Context

In a multi-tenant LLM gateway, semantic caching eliminates redundant upstream provider calls and refunds pre-flight TPM reservations for semantically equivalent prompts. However, a false-positive cache hit—returning a cached answer for a prompt that differs in a number, negation, entity, or requested operation (for example, `"What is the capital of France?"` vs `"What is the capital of Germany?"` or `"Enable TLS"` vs `"Disable TLS"`)—corrupts correctness and erodes user trust.

We need a default cosine similarity threshold (`gateway.cache.similarity-threshold`) and embedding/eligibility strategy that maximizes paraphrase recall while maintaining a **0.00% false-positive rate** on look-alike negative pairs.

## Decision

1. **Default cosine similarity threshold:** **`0.95`** (`gateway.cache.similarity-threshold=0.95`).
2. **Two-stage lookup:**
   - **Stage 1 (Exact):** SHA-256 hash over `(model, temperature, max_tokens, canonical_prompt)` scoped to `(tenant_id, model)`.
   - **Stage 2 (Semantic):** `pgvector` HNSW cosine similarity (`1 - (prompt_embedding <=> query_vector)`) scoped to `(tenant_id, model)` with `expires_at > NOW()`.
3. **Strict eligibility & safety guardrails:**
   - Cache only when `temperature <= 0.3`, `stream = false`, `tools`/`tool_choice` are absent, and `Cache-Control: no-cache` is not set.
   - Bypass caching when the PII/secret guard detects email addresses, card-like digit sequences, or API key prefixes (`sk-`, `lgk_live_`, `ghp_`).
   - Enforce a `200ms` embedding timeout and `150ms` vector lookup budget, degrading gracefully to `MISS` on any timeout or backend error.
   - Store responses asynchronously (`@Async`) only when `finish_reason = "stop"`.

## Evaluation Results

Evaluated via `SemanticCacheThresholdEvalTest` across **104 prompt pairs** (52 true paraphrases + 52 look-alike negatives covering entity swaps, number swaps, negations, and opposite operations) using the deterministic 1536-dim `EmbeddingClient.embedLocal` feature-hashed representation:

| Threshold | TP | FP | FN | TN | Precision | Recall | Hit Rate | False Positive Rate |
|-----------|----|----|----|----|-----------|--------|----------|---------------------|
| 0.80 | 51 | 8 | 1 | 44 | 86.44% | 98.08% | 56.73% | 15.38% |
| 0.85 | 49 | 0 | 3 | 52 | 100.00% | 94.23% | 47.12% | 0.00% |
| 0.88 | 49 | 0 | 3 | 52 | 100.00% | 94.23% | 47.12% | 0.00% |
| 0.90 | 48 | 0 | 4 | 52 | 100.00% | 92.31% | 46.15% | 0.00% |
| 0.92 | 46 | 0 | 6 | 52 | 100.00% | 88.46% | 44.23% | 0.00% |
| **0.95** | **45** | **0** | **7** | **52** | **100.00%** | **86.54%** | **43.27%** | **0.00%** |
| 0.97 | 45 | 0 | 7 | 52 | 100.00% | 86.54% | 43.27% | 0.00% |

## Rationale & Consequences

- At `0.80`, recall reaches `98.08%`, but **8 look-alike negatives** falsely hit (`15.38%` FPR, `86.44%` precision).
- While `0.85`–`0.92` also achieved `0.00%` FPR on this offline dataset, dense neural embeddings (`text-embedding-3-small`, `nomic-embed-text`) exhibit tighter cosine clustering (`0.88–0.93`) for topically related but semantically distinct queries. Selecting **`0.95`** as the default threshold provides a conservative safety margin against false positives across both local and neural embedding providers while retaining **`100.00%` precision** and **`86.54%` recall**.
- Tenants or operators needing higher recall for homogeneous FAQ workloads can lower `gateway.cache.similarity-threshold` via configuration without code changes.
