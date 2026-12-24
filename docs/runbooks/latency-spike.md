# Runbook: Latency Spike & Slow Upstream Responses

## Symptoms
- Elevated p95 / p99 request duration on `llm_gateway_latency_seconds` (`> 5s`).
- Upstream `TIMEOUT` error category increasing in `request_logs`.
- Alert: `LlmGatewayHighLatencyP95`.
- Slow time-to-first-token (TTFT) on SSE streaming responses or bulkhead saturation warnings (`bulkhead saturated`).

## Root Causes
- Upstream LLM provider tail latency spike or queued generation under peak demand.
- Jittered retry attempts adding delay before failover triggers.
- Bulkhead semaphore saturation (`gateway.resilience.bulkhead-max-concurrent-calls=50`) caused by slow in-flight requests holding permits.
- Slow `pgvector` cache lookups or embedding calls adding up to `150ms–200ms` overhead before provider routing.
- Database connection pool (HikariCP) or Redis timeout pressure.

## Diagnostics
1. Compare `histogram_quantile(0.95, ...)` on `llm_gateway_latency_seconds_bucket` grouped by `provider` and `cache` (`HIT` vs `MISS`).
2. Inspect OpenTelemetry spans (`auth`, `rate_limit`, `cache_lookup`, `provider_call`) for a slow `traceId` (`X-Trace-Id` response header) to isolate the slow stage.
3. Search structured logs for `"bulkhead saturated"`, `"TIMEOUT"`, and `"Semantic cache lookup exceeded"`.
4. Check `GET /admin/health/providers` for provider status and latency patterns.

## Remediation
1. If a single provider is slow, temporarily shift priority or disable it via `PATCH /admin/providers/{providerId}` so requests route directly to the faster backup without waiting for timeouts.
2. Confirm `gateway.http.read-timeout-ms` and `gateway.cache.lookup-timeout-ms` remain bounded so slow dependencies fail fast.
3. If concurrency saturation persists with healthy upstream latency, evaluate scaling gateway replicas horizontally or cautiously tuning `bulkhead-max-concurrent-calls` while watching upstream limits.
4. Confirm virtual-thread pinning is absent and Postgres/Redis connection pools are healthy before returning the provider to primary priority.
