# ADR 002: Distributed Rate Limiting with Redis Lua Token Buckets

- **Status:** Accepted
- **Date:** 2026-12-16
- **Deciders:** Project author

## Context

A multi-tenant LLM gateway faces two distinct abuse and fairness challenges that cannot be solved by simple request-count limits alone:

1. **Request bursts vs. token cost disparity:** One tenant sending 10 tiny 20-token prompts consumes vastly fewer provider resources than another sending 10 requests with `max_tokens: 4000`. The gateway must enforce both **requests per minute (RPM)** and **tokens per minute (TPM)** independently per tenant, plus a **monthly token budget**.
2. **Unknown output length up front:** Unlike traditional APIs where payload size is known at ingress, an LLM response's completion token count is only known *after* the provider finishes generating.
3. **Multi-instance atomicity and clock skew:** Multiple gateway pods running Java 21 virtual threads cannot use separate in-memory counters or non-atomic Redis `GET` + `SET` calls, which suffer from race conditions under concurrency and clock drift across pods.

## Decision

Implement **distributed per-tenant RPM and TPM token buckets in Redis using atomic Lua scripts** (executed via `EVALSHA`), combined with **pre-flight TPM reservation and post-flight reconciliation**, a **Redis-backed monthly token counter periodically flushed to PostgreSQL**, and a **conservative per-instance fail-open fallback** if Redis becomes unreachable.

### Key Design Choices

1. **Token bucket via atomic Lua (`token_bucket_acquire.lua` & `token_bucket_reconcile.lua`):**
   - Each tenant has isolated Redis keys using `{tenantId}` hash tags (`rl:{tenantId}:rpm`, `rl:{tenantId}:tpm`, `budget:{tenantId}:{yyyyMM}`) so all keys for a tenant hash to the same Redis Cluster slot.
   - Scripts read `redis.call('TIME')` directly on the Redis server instead of relying on gateway JVM clocks, eliminating cross-pod clock skew (Failure Scenario 23).
   - If RPM succeeds and TPM is rejected, the gateway immediately refunds 1 RPM token via `token_bucket_reconcile.lua` so blocked TPM bursts do not waste RPM quota.
2. **TPM reserve-and-reconcile:**
   - Pre-flight (after JSON parsing and Bean Validation): reserve `estimatedPromptTokens + max_tokens` (or a bounded default when `max_tokens` is omitted).
   - Post-flight (sync and streaming): reconcile `delta = reserved - actualTotalTokens` atomically, refunding unused tokens (or full reservation on provider failure / cache hit) and deducting any extra tokens if an un-capped response exceeded the default estimate.
   - Streaming responses read upstream final `Usage` chunks when available (Ollama `eval_count`, OpenAI usage chunk) or fall back to streamed character-length estimation.
3. **Monthly token budget persistence:**
   - Hot path reads/increments `budget:{tenantId}:{yyyyMM}` in Redis (`monthly_budget_increment.lua`), hydrating once from PostgreSQL `tenant_monthly_usage` if missing.
   - A `@Scheduled` job flushes dirty tenant-month counters to PostgreSQL using an idempotent `GREATEST()` upsert (`ON CONFLICT ... DO UPDATE SET tokens_used = GREATEST(...)`), so concurrent pods never overwrite a newer total with a stale snapshot.
4. **Fail-open conservative local fallback (Failure Scenario 8):**
   - Lettuce command timeout is kept tight (`250ms`). If Redis fails or times out, `RateLimiterService` fails open to `LocalRateLimiterFallback` (Caffeine cache of `ReentrantLock`-guarded token buckets scaled to 50% of tenant RPM/TPM per instance) and records a fallback metric (`gateway.ratelimit.redis.fallback`).
   - Availability beats strict global exactness during a Redis outage, while the local cap prevents a noisy tenant from melting upstream LLM providers.

## Options Considered

### Option A: Fixed-Window Counter (`INCR` + `EXPIRE`)
- **Rejected:** Allows 2x boundary bursts across minute edges (e.g., full limit at `:59` and again at `:00`), and `INCR` + `EXPIRE` without Lua risks orphaned keys without TTL if a pod crashes between commands.

### Option B: Sliding Window Log (Redis `ZSET`)
- **Rejected:** Storing every request timestamp and token cost in a sorted set scales `O(N)` memory with traffic volume, which gets expensive for high-TPM tenants (e.g., 100k+ TPM) compared to `O(1)` hash fields (`tokens`, `ts`) in a token bucket.

### Option C: Fail-Closed on Redis Outage
- **Rejected:** Blocking all paying tenants with `503` whenever Redis restarts or experiences a transient network blip unnecessarily turns a rate-limiter outage into a total gateway outage. A conservative per-instance local bucket bounds risk while preserving availability.

## Consequences

- **Positive:**
  - `O(1)` memory per tenant regardless of request rate.
  - Strictly atomic check-and-deduct and race-free reconciliation under high virtual-thread concurrency.
  - Protects against `max_tokens` cost attacks up front while charging fairly for actual consumption afterward.
  - Graceful degradation during Redis outages.
- **Negative / Trade-offs:**
  - During a Redis outage across `N` gateway replicas, effective aggregate burst limit becomes `N * fallbackScale * limit` until Redis recovers, and monthly budget enforcement pauses temporarily (bounded by per-instance TPM).
  - Requires Redis 5+ (satisfied by Redis 7) because the Lua scripts call `TIME` before writing (`HSET` / `PEXPIRE`).

## When We Would Revisit

- **Strict hard-cap billing compliance:** If tenants have strict zero-overage contractual caps that cannot tolerate even temporary per-instance fallback during Redis outages, switch `gateway.rate-limit.redis-fallback-enabled` or add a fail-closed mode per tenant tier.
- **Multi-region active-active gateways:** If requests for the same tenant hit multiple geographically distant regions concurrently, replace single-cluster Redis buckets with regional quota allocations + asynchronous global reconciliation.
