# Security and Failure Scenarios

Companion to `architecture.md` and `component-design.md`.

---

## Part A: Security

### A1. Assets and trust boundaries

| Asset | Why it matters |
|---|---|
| Tenant API keys | Grant access to paid provider usage |
| Provider API keys | Direct financial exposure and account risk |
| Prompts and responses | May contain personal or confidential data |
| Semantic cache | Could leak one tenant's data to another if isolation fails |
| Admin plane | Can change limits, providers and keys |
| Incident analyzer | Reads logs (untrusted data) and drives an LLM |

Trust boundaries: Internet to gateway, gateway to providers, gateway to data stores, operator to admin plane.

### A2. Threats and controls

| Threat | Control |
|---|---|
| Stolen or leaked tenant key | Keys stored only as SHA-256 hashes. Prefix shown for identification. Revocation via admin API. Per-key last-used tracking. Secret-scanning in CI. |
| Brute-forcing keys | 256-bit random keys, negative auth cache, rate limit on failed auth per source IP. |
| Cross-tenant data leakage via cache | Every cache query filters by `tenant_id` and `model`. A test asserts tenant A never receives tenant B's entry, including identical prompts. |
| Cross-tenant leakage in logs or analyzer | Admin plane only. Analyzer filters by tenant when asked. Digests do not include raw prompts. |
| Provider keys exposed | Stored in environment or Kubernetes secrets, never in the database or logs. Redacted from errors. Rotated without redeploy where possible. |
| Prompt or response data in logs | Prompts and responses are not logged by default. Debug logging requires an explicit tenant flag with expiry. Redaction filter for emails, card-like numbers and key patterns. |
| Cache poisoning | Cache only responses with `finish_reason = stop` from a successful provider call, at low temperature. Per-entry TTL. Admin endpoint to purge by tenant. |
| Prompt injection into the analyzer (via log text) | Logs are summarized into digests and treated as data. The system prompt forbids following instructions in context. Output is validated against a schema and citations. The analyzer is read-only and has no tools that change state. |
| Abuse and denial of service | Request size limits at ingress and in the app. Max messages and max tokens per plan. Per-tenant RPM and TPM. Per-provider bulkheads. Global concurrency cap. |
| Cost attacks (very large `max_tokens`) | Plan-level cap on `max_tokens`. TPM reservation uses the requested maximum. Monthly budget enforcement. |
| Admin plane takeover | Separate path and token from tenant keys. Short-lived admin JWTs. Network restriction (internal ingress only). All admin actions audit-logged. |
| Interception in transit | TLS everywhere. Optional mTLS to internal components. HSTS at the edge. |
| Vulnerable dependencies | Dependabot or Renovate, OWASP dependency check and container scan in CI. |
| Container or cluster compromise | Non-root containers, read-only root filesystem, dropped capabilities, resource limits, Kubernetes network policies (gateway may reach only Postgres, Redis and provider endpoints). |
| Repudiation | Structured audit log for key creation and revocation, limit changes, provider changes. |

### A3. Security requirements checklist

- [ ] Keys: generated with a CSPRNG, shown once, stored as hash, constant-time comparison
- [ ] No secrets in logs, traces, error messages or metrics labels
- [ ] Request body size limit and JSON depth limit
- [ ] Strict validation: roles enum, array bounds, numeric ranges
- [ ] Tenant isolation test suite (cache, limits, usage, analyzer)
- [ ] Separate admin authentication, with audit log
- [ ] Rate limiting on failed authentication
- [ ] Secrets from environment or Kubernetes secrets only
- [ ] CI gates: dependency scan, container scan, secret scan
- [ ] Data retention: `request_logs` and cache TTLs documented and enforced
- [ ] Per-tenant switch to disable caching for sensitive workloads

### A4. Data handling notes

- Responses stored in the semantic cache are tenant data at rest. Encrypt the database volume and document the TTL.
- Embeddings of prompts can leak information about the prompts. Treat the `semantic_cache` table with the same sensitivity as the prompts.
- Offer a documented deletion path (purge cache and logs by tenant) for compliance requests.

### A5. OWASP API Security Top 10 mapping

| Risk | Where it is handled |
|---|---|
| Broken object level authorization | Tenant id always comes from the key, never from the request body |
| Broken authentication | Hashed keys, revocation, admin plane separation |
| Broken object property level authorization | Admin schemas separate from gateway schemas. No secrets in responses |
| Unrestricted resource consumption | Size limits, RPM and TPM, budgets, bulkheads |
| Broken function level authorization | Admin endpoints require admin token |
| Unrestricted access to sensitive business flows | Cost caps and monthly budgets |
| Server-side request forgery | Gateway only calls configured provider URLs. No user-supplied URLs |
| Security misconfiguration | Hardened container, secure defaults, config validation at startup |
| Improper inventory management | OpenAPI is the source of truth. Unlisted routes are denied |
| Unsafe consumption of APIs | Provider responses validated and size-limited before use |

---

## Part B: Failure scenarios

Principles:
1. Protect the client first: fail fast with a clear error and a request id.
2. Protect providers: no retry storms. Retries are limited, jittered and bounded by a deadline.
3. Degrade features before degrading availability: the cache, analyzer and logging are optional. Auth and routing are not.
4. Make every failure visible in metrics, and testable.

### B1. Scenario catalog

| # | Scenario | Detection | System behavior | Client sees | Recovery and test |
|---|---|---|---|---|---|
| 1 | Provider slow or timing out | Call duration over timeout | One jittered retry, then fail over. Breaker counts failure | Slower success, `X-Gateway-Failovers: 1` | Chaos test: mock provider with 15 s delay |
| 2 | Provider returns 5xx | Status code | Retry once, then fail over. Breaker opens at threshold | Success from backup | Mock returns 503. Assert breaker opens |
| 3 | Provider returns 429 | Status code and `Retry-After` | No retry on same provider, fail over, mark provider as backing off | Success from backup | Mock 429 with header |
| 4 | All providers down | No candidates left | Return 503 with `Retry-After`, alert fires | 503 `provider_unavailable` | Disable all mock providers. Verify alert and recovery via half-open probe |
| 5 | Provider fails before first stream chunk | Error or time-to-first-token deadline | Fail over transparently | Stream starts from backup | Streaming chaos test |
| 6 | Provider fails mid-stream | Upstream error after chunk 1 | Cannot fail over. End with error event, close cleanly, record partial usage | Truncated stream with error event | Test asserts error event and no hung connection |
| 7 | Client disconnects mid-stream | Emitter completion or error callback | Cancel upstream call, release bulkhead permit, record partial usage | n/a | Test that upstream request is cancelled |
| 8 | Redis unavailable | Command errors or timeouts | Fail open with a conservative per-instance in-memory limiter. Log and alert. Budget enforcement paused | Normal responses. Rate-limit headers may be absent | Stop the Redis container during a k6 run. See ADR 002 |
| 9 | Postgres unavailable | Connection errors | Auth continues from the key cache for known keys (stale up to TTL). Unknown keys fail closed. Cache lookups bypassed. Usage records buffered in a bounded queue, dropped with a metric when full | Mostly normal. New keys fail | Stop Postgres. Verify known keys work and queue drains after recovery |
| 10 | Embedding service down or slow | Timeout on embed call | Treat as cache miss. Skip cache write | Normal, slower, no cache | Mock embedding timeout |
| 11 | pgvector query slow | Lookup over 150 ms | Abort lookup, treat as miss, record metric | Normal | Load test with large cache table |
| 12 | Semantic cache returns a wrong answer | Evaluation set precision below target, user reports | Raise threshold, purge affected entries, per-tenant disable switch | Wrong cached answer (the risk) | Evaluation set in CI, tenant purge endpoint |
| 13 | Retry storm after a provider recovers | Request rate spike on one provider | Breaker half-open allows only a few probes, bulkhead limits concurrency, jitter spreads retries | Normal | Chaos test: recover provider under load |
| 14 | Gateway pod crashes mid-request | Kubernetes restart, client connection reset | In-flight requests lost. TPM reservations expire with the bucket TTL. Readiness probe removes the pod | Connection error, client retries | Kill pod during load test. Verify no stuck reservations |
| 15 | Rolling deployment | Pod termination | Graceful shutdown: stop accepting, drain in-flight (including streams) up to a grace period | None if drained | Deploy during load test |
| 16 | Tenant exceeds limits | Bucket empty | 429 with `Retry-After`. Other tenants unaffected | 429 | k6 with a noisy tenant |
| 17 | Monthly budget exhausted | Budget counter | 429 `quota_exceeded` until reset or an admin raises the budget | 429 | Set tiny budget in test |
| 18 | Invalid or expired provider key | Provider returns 401 or 403 | Fail over, mark provider `DOWN` for config reasons, page the operator. Do not retry | Success from backup | Mock 401 |
| 19 | Malformed or oversized request | Validation | Reject before any external call | 400 or 413 | Fuzz and boundary tests |
| 20 | Provider returns malformed response | Parse error | Treat as non-retryable `provider_error` for that provider and fail over once | 502 if no backup | Mock returns invalid JSON |
| 21 | Analyzer LLM fails or returns invalid JSON | Parse or citation validation fails | One retry with a correction message, then return 503 with a message. Gateway traffic is unaffected | 503 on the admin call only | Mock LLM invalid output |
| 22 | Digest job fails | Job error metric | Previous digests remain. Analyzer notes the missing window | Analysis marked low confidence | Kill job mid-run |
| 23 | Clock skew between pods | Inconsistent limiter results | Limiter uses Redis `TIME`, not pod clocks | None | Unit test with skewed clocks |
| 24 | Misconfiguration at startup (missing keys, bad model aliases) | Startup validation | Fail fast and refuse to become ready | Not routed to this pod | Startup test with bad config |

### B2. Fail-open and fail-closed decisions

| Dependency | If it fails | Decision | Reason |
|---|---|---|---|
| Redis (rate limits) | Fail open with local fallback limiter | Availability over exactness | Local limiter still bounds damage |
| Redis (monthly budget) | Fail open, reconcile later | Same | Over-spend is bounded by TPM |
| Auth key store (Postgres), known key | Serve from cache | Availability | Revocation delay equals the cache TTL |
| Auth key store, unknown key | Fail closed | Security | Cannot verify the caller |
| Semantic cache | Bypass | Cache is an optimization | Correctness unaffected |
| Usage logging | Buffer then drop | Do not block user traffic | Metrics still record events |
| Admin plane | Fail closed | Security | Mutations need verified operators |
| Analyzer | Fail closed for that endpoint only | It is advisory | Does not affect gateway traffic |

### B3. Timeouts and limits (defaults to start with)

| Setting | Default |
|---|---|
| Connect timeout to provider | 2 s |
| Total deadline (non-stream) | 30 s |
| Time to first token (stream) | 10 s |
| Retry attempts per provider | 1, with 100 to 300 ms jitter |
| Cache lookup budget | 150 ms |
| Auth cache TTL (positive / negative) | 60 s / 10 s |
| Breaker open duration | 30 s |
| Request body limit | 1 MB (configurable per plan) |
| Max messages per request | 200 |

### B4. Chaos test plan

Run each scenario against the mock provider and record behavior in `docs/benchmarks.md`.

1. Primary provider returns 503 for 60 seconds under load. Expect: failover, breaker opens, recovery via half-open.
2. Primary provider has a 15-second latency spike. Expect: timeouts, failover, no thread or permit leak.
3. All providers fail, then recover. Expect: 503s with `Retry-After`, then smooth recovery with no thundering herd.
4. Redis stopped for 2 minutes. Expect: fail open, alert, limits restored afterward.
5. Postgres stopped for 2 minutes. Expect: known keys keep working, cache bypassed, log queue drains.
6. Client disconnects mid-stream (1000 times). Expect: no leaked upstream connections.
7. Pod killed during load. Expect: only in-flight requests affected, no stuck reservations.
8. Noisy tenant at 10x limit. Expect: others unaffected, p95 latency stable.

### B5. Alerts that map to these scenarios

| Alert | Condition |
|---|---|
| Provider error rate high | Over 10% for 5 minutes |
| Breaker open | Any provider open for over 2 minutes |
| All providers unavailable | Any 503 `provider_unavailable` in 1 minute |
| Redis fallback active | Fail-open counter increasing |
| Postgres errors | Connection errors over threshold |
| Cache false-positive reports | Manual or evaluation failure |
| Provider auth failures | Any 401 or 403 from a provider |
| p95 latency regression | Over 2x baseline for 10 minutes |
