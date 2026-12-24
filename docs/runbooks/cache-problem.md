# Runbook: Semantic Cache Degradation & Cache Problems

## Symptoms
- Sharp drop in cache hit ratio on Dashboard `04 - Semantic Cache Performance`.
- High `miss` or `bypass` counts in `gateway_cache_lookups_total`.
- Elevated upstream token usage and `gateway_cost_usd_total` despite repeated prompts.
- Reports of stale or incorrect cached answers (false-positive semantic hits).

## Root Causes
- Embedding service timeouts exceeding `gateway.cache.embedding-timeout-ms` (`200ms`), degrading lookups to `MISS`.
- `pgvector` HNSW similarity lookup exceeding `gateway.cache.lookup-timeout-ms` (`150ms`), aborting to `MISS`.
- Clients sending `Cache-Control: no-cache`, high `temperature > 0.3`, `stream=true`, or `tools` fields (expected `BYPASS`).
- Similarity threshold set too low causing false-positive cache hits across look-alike prompts.
- Stale or poisoned entries remaining before TTL expiration.

## Diagnostics
1. Check `GET /admin/cache/stats` for `activeEntries` and `totalHits`.
2. Inspect `sum by (result) (rate(gateway_cache_lookups_total[5m]))` for `hit`, `miss`, and `bypass` ratios.
3. Search JSON logs for `"Semantic cache lookup exceeded"` or `"Embedding call failed"`.
4. Verify PostgreSQL/pgvector CPU, disk I/O, and `idx_semantic_cache_embedding_hnsw` index usage (`EXPLAIN ANALYZE`).

## Remediation
1. If wrong or stale answers are reported, immediately purge affected entries using `DELETE /admin/cache?tenantId={tenantId}` (or global `DELETE /admin/cache`).
2. Raise `gateway.cache.similarity-threshold` (default `0.95`; see `docs/adr/003-semantic-cache-threshold.md`) and run `SemanticCacheThresholdEvalTest` to confirm `0.00%` FPR.
3. If embedding latency is spiking, switch `gateway.cache.embedding-provider` or temporarily set `gateway.cache.enabled=false` — traffic remains healthy via cache bypass.
4. For sensitive tenants that must never cache responses, add the tenant name to `gateway.cache.disabled-tenants` or pass `Cache-Control: no-cache`.
