# Runbook: Rate-Limit Storm & Quota Exhaustion

## Symptoms
- Spike in HTTP `429 Too Many Requests` (`rate_limit_exceeded` or `quota_exceeded`).
- Rising `gateway_ratelimit_rejections_total` broken down by `limit` (`rpm`, `tpm`, or `budget`).
- Optional spike in `gateway_ratelimit_redis_fallback_total` if Redis becomes unavailable and the conservative local fallback limiter activates.
- Alert: `LlmGatewayRateLimitStorm`, `LlmGatewayRedisRateLimitFallback`.

## Root Causes
- Single noisy tenant sending traffic far above its configured `rpm_limit` or `tpm_limit`.
- Runaway client retry loop without exponential backoff / respecting `Retry-After`.
- Tenant exhausting `monthly_token_budget` earlier than expected.
- Redis outage forcing per-instance fallback rate limiting at scaled capacity (`gateway.rate-limit.redis-fallback-scale=0.5`).

## Diagnostics
1. Query `sum by (limit) (rate(gateway_ratelimit_rejections_total[5m]))` in Prometheus to distinguish `rpm`, `tpm`, and `budget` rejections.
2. Check structured JSON logs and `request_logs` grouped by `tenant_id` for `429` counts and top callers.
3. Inspect `GET /admin/tenants` to compare tenant plan limits (`rpmLimit`, `tpmLimit`, `monthlyTokenBudget`).
4. Check Redis health (`redis-cli ping`) and `gateway_ratelimit_redis_fallback_total`.

## Remediation
1. Confirm non-noisy tenants remain unaffected (check latency p95 and error rate per tenant).
2. Contact the noisy tenant owner to honor `Retry-After` headers and add exponential backoff with jitter.
3. If the traffic spike is legitimate, raise `rpmLimit`, `tpmLimit`, or `monthlyTokenBudget` via `PATCH /admin/tenants/{tenantId}` (evicts local API-key cache immediately).
4. If Redis is down, restore Redis connectivity; the gateway will automatically exit `LocalRateLimiterFallback` and flush pending monthly budget increments to PostgreSQL.
