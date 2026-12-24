# Runbook: Provider Outage & Circuit Breaker Open

## Symptoms
- Elevated HTTP `503` / `502` error rates on `llm_gateway_requests_total`.
- Upstream `error_type` values such as `SERVER_ERROR`, `AUTH_CONFIG`, or repeated `TIMEOUT`.
- Circuit breaker state gauge `llm_gateway_circuit_breaker_state` equals `2` (`OPEN`).
- Rising `gateway_failovers_total` from primary provider (e.g., `openai`) to backup (`ollama` or `mock`).
- Alerts: `LlmGatewayHighErrorRate`, `LlmGatewayCircuitBreakerOpen`.

## Root Causes
- Upstream provider regional outage or degraded 5xx responses.
- Invalid, expired, or rotated provider API key returning `401` or `403` (`AUTH_CONFIG`).
- Exhausted provider quota or sustained `429` `RATE_LIMITED` backoff window.

## Diagnostics
1. Check `GET /admin/health/providers` with the admin bearer token to inspect circuit breaker state, failure reason, and active `429` backoff window.
2. Inspect `GET /admin/providers` to verify provider `enabled` flags and priorities.
3. Inspect Prometheus `sum by (provider, status) (rate(llm_gateway_requests_total[5m]))` and `gateway_failovers_total`.
4. Filter structured JSON logs by `traceId` / `requestId` for `ProviderRouter` failure categories (`SERVER_ERROR`, `AUTH_CONFIG`, `RATE_LIMITED`).

## Remediation
1. If a single provider is failing (`SERVER_ERROR`), confirm traffic is failing over automatically; optionally disable it temporarily via `PATCH /admin/providers/{providerId}` with `{"enabled": false}`.
2. If `error_type` is `AUTH_CONFIG` (`401`/`403`), rotate `OPENAI_API_KEY` (or the relevant provider secret) in Kubernetes/env secrets and redeploy or restart pods.
3. Do **not** force-close an open circuit breaker while upstream health checks fail; wait for the `HALF_OPEN` probe window (`30s`) to confirm recovery.
4. Once `GET /admin/health/providers` reports healthy responses, re-enable the provider if manually disabled and verify `llm_gateway_circuit_breaker_state` returns to `0` (`CLOSED`).
