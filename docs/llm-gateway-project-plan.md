# Multi-Tenant LLM Gateway with AI Incident Analyzer
### Detailed build plan for a backend job switch (AI era)

> **Assumptions:** Java 21 + Spring Boot 3.2+ (Spring MVC with virtual threads, no WebFlux), ~10-12 hrs/week, 8 weeks to a finished "core" version, 2-3 optional stretch weeks. If your stack is different (Node/Python), the architecture still applies; only the library names change.

---

## 1. Goal and positioning

**One-line pitch (use on resume/LinkedIn/README):**
> A multi-tenant gateway that sits in front of multiple LLM providers and gives teams reliable, cost-aware, observable access, with automatic failover, per-tenant rate limiting, semantic caching, and an AI assistant that analyzes the gateway's own incidents.

**What interviewers should conclude after seeing it:**
1. You can build *reliable systems around LLMs* (not just call an API).
2. You understand distributed-systems trade-offs (rate limiting, caching, failure handling, backpressure).
3. You ship production-style work: tests, metrics, CI/CD, containers, docs.

**Differentiator vs LiteLLM / Portkey / Kong AI Gateway:** the **Incident Analyzer**. The gateway analyzes its own logs and metrics with RAG and explains outages in plain language. Lead with this in demos.

---

## 2. Scope: Core vs Stretch

| Component | Core (weeks 1-8) | Stretch |
|---|---|---|
| OpenAI-compatible gateway API (sync + streaming) | Yes | |
| Multi-provider routing + failover + circuit breaker | Yes | Cost/latency-based routing |
| Multi-tenancy, API keys, quotas | Yes | OAuth/JWT for admin users |
| Redis rate limiting (requests + tokens) | Yes | Sliding-window variant |
| Semantic cache (pgvector) | Yes | Per-tenant cache policies |
| Observability (Prometheus, Grafana, tracing) | Yes | |
| Incident Analyzer (RAG over logs/runbooks) | Yes | Auto-triggered from alerts |
| Docker Compose + CI | Yes | |
| Kubernetes (Helm/manifests) | Basic | HPA, ingress, secrets |
| Kafka anomaly detection | | Yes |
| React + TypeScript admin dashboard | Minimal (Grafana first) | Full dashboard |

**Rule:** do not start a stretch item until the core demo is deployed and the README is done.

---

## 3. Architecture

```
                    +--------------------+
  Client apps  -->  |   Gateway API      |  (Spring Boot MVC + virtual threads)
 (API key)          |  /v1/chat/completions
                    +---------+----------+
                              |
        +---------------------+---------------------+
        |                     |                     |
   Auth + Tenant        Rate Limiter           Semantic Cache
   resolution           (Redis + Lua)          (pgvector lookup)
        |                     |                     |
        +---------------------+----------+----------+
                                         | cache miss
                                  +------v-------+
                                  |   Router     |
                                  | health, cost,|
                                  | priority     |
                                  +--+---+----+--+
                                     |   |    |
                              OpenAI  Anthropic  Ollama/Mock
                              (adapters + circuit breakers)

   Every request --> usage log (PostgreSQL) + metrics (Micrometer -> Prometheus)
                                  |
                      +-----------v-----------+
                      |  Incident Analyzer    |
                      |  RAG: logs, metrics   |
                      |  summaries, runbooks  |
                      +-----------------------+
```

### Request flow (the story you will tell in interviews)
1. Client sends request with API key.
2. Gateway resolves tenant, loads plan/quota.
3. Rate limiter checks requests/min and tokens/min in Redis (atomic Lua script).
4. Semantic cache: embed the prompt, search pgvector for similarity above a threshold *within that tenant and model scope*.
5. On miss, router picks a provider (priority + health), calls it with timeout/retry.
6. On failure, circuit breaker opens and the router fails over to the next provider.
7. Response is returned (streamed or not), cached asynchronously, and usage is recorded.

---

## 4. Tech stack

| Concern | Choice | Why |
|---|---|---|
| Language/framework | Java 21, Spring Boot 3.2+, Spring MVC + virtual threads | Simple blocking code that scales for I/O-bound proxying; easy to debug; streaming via `SseEmitter` |
| LLM abstraction | Spring AI (for embeddings + RAG), own provider adapters for the gateway path | Gateway needs fine-grained failover control |
| Resilience | Resilience4j (circuit breaker, retry, timeout, bulkhead) | Standard, well documented |
| Rate limiting | Redis + Lua script | Atomic, shared across instances |
| DB | PostgreSQL 16 + pgvector | One DB for relational data and vectors |
| Migrations | Flyway | Versioned schema |
| Metrics/tracing | Micrometer, Prometheus, Grafana, OpenTelemetry (+ Jaeger or Tempo) | Production-style observability |
| Testing | JUnit 5, Testcontainers, WireMock, k6 | Realistic integration + load tests |
| Packaging | Docker, Docker Compose, Helm (basic) | Reproducible demo |
| CI | GitHub Actions | Build, test, image push |
| Stretch | Kafka, React + TypeScript + Vite | Anomaly detection, admin UI |

---

## 5. Repository structure

```
llm-gateway/
  README.md
  docs/
    architecture.md
    adr/                  # Architecture Decision Records (very impressive)
      001-virtual-threads-vs-webflux.md
      002-redis-lua-rate-limit.md
      003-semantic-cache-threshold.md
    benchmarks.md
    runbooks/             # Used as RAG source for the analyzer
  gateway/                # Spring Boot app
    src/main/java/.../
      api/                # controllers, DTOs (OpenAI-compatible)
      auth/               # API key filter, tenant context
      ratelimit/
      cache/
      routing/
      provider/           # OpenAiAdapter, AnthropicAdapter, MockAdapter
      usage/
      analyzer/
      config/
    src/test/...
  deploy/
    docker-compose.yml
    helm/
    grafana/dashboards/
    prometheus/
  loadtest/               # k6 scripts
  .github/workflows/
```

---

## 6. Data model (PostgreSQL)

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE tenants (
  id UUID PRIMARY KEY,
  name TEXT NOT NULL,
  plan TEXT NOT NULL DEFAULT 'free',
  rpm_limit INT NOT NULL DEFAULT 60,
  tpm_limit INT NOT NULL DEFAULT 40000,
  monthly_token_budget BIGINT,
  created_at TIMESTAMPTZ DEFAULT now()
);

CREATE TABLE api_keys (
  id UUID PRIMARY KEY,
  tenant_id UUID REFERENCES tenants(id),
  key_hash TEXT NOT NULL UNIQUE,      -- store only a hash (SHA-256), never the key
  label TEXT,
  active BOOLEAN DEFAULT true,
  created_at TIMESTAMPTZ DEFAULT now()
);

CREATE TABLE providers (
  id UUID PRIMARY KEY,
  name TEXT NOT NULL,                 -- openai, anthropic, ollama, mock
  priority INT NOT NULL,
  enabled BOOLEAN DEFAULT true,
  cost_per_1k_input NUMERIC(10,6),
  cost_per_1k_output NUMERIC(10,6)
);

CREATE TABLE request_logs (
  id UUID PRIMARY KEY,
  tenant_id UUID,
  provider TEXT,
  model TEXT,
  status INT,
  cache_hit BOOLEAN,
  failover_count INT DEFAULT 0,
  input_tokens INT,
  output_tokens INT,
  latency_ms INT,
  error_type TEXT,
  created_at TIMESTAMPTZ DEFAULT now()
);
CREATE INDEX ON request_logs (tenant_id, created_at);

CREATE TABLE semantic_cache (
  id UUID PRIMARY KEY,
  tenant_id UUID NOT NULL,
  model TEXT NOT NULL,
  prompt_hash TEXT NOT NULL,
  prompt_embedding vector(1536),
  response JSONB NOT NULL,
  hit_count INT DEFAULT 0,
  created_at TIMESTAMPTZ DEFAULT now(),
  expires_at TIMESTAMPTZ
);
CREATE INDEX ON semantic_cache USING hnsw (prompt_embedding vector_cosine_ops);

CREATE TABLE incident_docs (            -- RAG corpus
  id UUID PRIMARY KEY,
  source TEXT,                          -- runbook | incident_summary | log_digest
  content TEXT,
  embedding vector(1536),
  created_at TIMESTAMPTZ DEFAULT now()
);
```

---

## 7. API design

**Gateway (OpenAI-compatible so existing SDKs work):**
- `POST /v1/chat/completions` (supports `stream: true` via SSE)
- `POST /v1/embeddings`

**Admin:**
- `POST /admin/tenants`, `GET /admin/tenants/{id}/usage`
- `POST /admin/tenants/{id}/keys`
- `PATCH /admin/providers/{id}` (enable/disable, change priority)
- `GET /admin/health/providers`

**Analyzer:**
- `POST /admin/incidents/analyze` with `{ "from": "...", "to": "..." }` returns summary, probable root cause, evidence, suggested actions
- `POST /admin/incidents/ask` with a free-form question about gateway behavior

**Standard error shape** (copy the OpenAI style): `{ "error": { "type": "rate_limit_exceeded", "message": "...", "retry_after": 12 } }` and return `429` with a `Retry-After` header.

---

## 8. Week-by-week plan

### Week 1: Foundation and gateway skeleton
**Build**
- Repo, Gradle/Maven, Spring Boot 3.2+ (Spring MVC) project with virtual threads enabled (`spring.threads.virtual.enabled=true`), Docker Compose with Postgres + Redis.
- Flyway migrations for the schema above (except vector tables, which come in week 4).
- API key authentication filter: hash incoming key, resolve tenant, store it in a request-scoped holder (a `ThreadLocal` or request-scoped bean, always cleared in a `finally` block).
- `MockProvider` that simulates latency, errors, and streaming. **Build this first; it makes every later test deterministic and free.**
- `POST /v1/chat/completions` returning mock responses (non-streaming).

**Done when:** `curl` with a valid key gets a response; invalid key gets 401; CI runs the build.

**Interview talking point:** why virtual threads over WebFlux for an I/O-bound proxy (simplicity, debuggability, familiar tooling), what you give up (built-in backpressure, lower resource use at extreme concurrency), and when you would switch to reactive. Capture this in `docs/adr/001-virtual-threads-vs-webflux.md`.

### Week 2: Real providers and streaming
**Build**
- `ProviderAdapter` interface: `chat()`, `chatStream()`, `health()`.
- Implement OpenAI and one more (Anthropic or Ollama for a free local option).
- Normalize requests/responses to one internal format and map back to the OpenAI-style response.
- Use `RestClient` for non-streaming provider calls. For streaming, read the upstream SSE stream on a virtual thread and forward chunks to the client with `SseEmitter` (or `StreamingResponseBody`).
- Handle cancellation correctly: when the client disconnects (`onCompletion`/`onTimeout`/`onError` callbacks on the emitter), close the upstream connection so you do not leak it or keep paying for tokens.
- Token counting (use provider usage fields; estimate if absent).

**Done when:** same request works against two real providers and the mock; streaming works from curl.

**Interview talking point:** how you handle client disconnect mid-stream and avoid leaking upstream connections.

### Week 3: Routing, failover, resilience
**Build**
- Router with strategies: `PRIORITY` (default), `LEAST_LATENCY`, `COST` (stretch).
- Resilience4j per provider: timeout, retry with backoff + jitter (only on retryable errors such as 5xx/429/timeouts, never on 4xx), circuit breaker, bulkhead.
- Failover: on failure, try the next provider; record `failover_count`.
- **Streaming rule:** failover is only safe *before the first token is sent*. Document what you do after (return error / terminate stream cleanly).
- Background health checker updating provider status.
- **Virtual-thread safeguards:** because virtual threads make it cheap to start thousands of concurrent calls, cap concurrency per provider with a Resilience4j bulkhead (semaphore) so you never overload an upstream. On Java 21, avoid `synchronized` blocks around blocking calls (they can pin the carrier thread); use `ReentrantLock` instead.
- Chaos tests using the mock provider (inject 500s, timeouts, slow responses).

**Done when:** killing the primary provider in a test results in a successful response from the secondary within the timeout budget; breaker state visible in metrics.

**Interview talking points:** retry storms, idempotency, why jitter, half-open breaker behavior, mid-stream failure semantics.

### Week 4: Redis rate limiting and quotas
**Build**
- Two limits per tenant: **requests/min** and **tokens/min**.
- Implement with a Redis Lua script for atomicity (token bucket or sliding window counter). Start with token bucket.
- Because output tokens are unknown up front: reserve estimated tokens at request time, then reconcile after the response.
- Return `429` + `Retry-After` and `X-RateLimit-*` headers.
- Monthly budget enforcement (Postgres counter, cached in Redis).
- Decide fail-open vs fail-closed if Redis is down (document it in an ADR; fail-open with a local fallback limiter is a good answer).

**Done when:** a k6 test with 3 tenants shows each is limited independently, and one noisy tenant does not affect others.

**Interview talking points:** fixed window vs sliding window vs token bucket, race conditions without Lua, clock skew, hot keys.

### Week 5: Semantic caching with pgvector
**Build**
- Embed the prompt (use a small embedding model or local model), search `semantic_cache` filtered by `tenant_id` + `model` with cosine similarity.
- Exact-match fast path first (`prompt_hash`), semantic search second.
- Configurable similarity threshold (start around 0.95 and tune with data) and TTL.
- Cache only when safe: skip for `temperature > 0.3`, tool calls, requests containing user-specific/PII markers, or when the client sends `Cache-Control: no-cache`.
- Write to cache asynchronously so it never adds to response latency.
- Add `X-Cache: HIT|MISS` and `X-Cache-Similarity` headers.
- Build a small evaluation set (e.g. 100 paraphrased prompt pairs, some that should match and some that look similar but must not) and measure **precision of cache hits**.

**Done when:** you can show hit rate, latency saved, cost saved, and a false-positive rate from your eval set.

**Interview talking points:** why semantic caches can return wrong answers, tenant isolation, invalidation, embedding cost vs savings, HNSW vs IVFFlat.

### Week 6: Observability
**Build**
- Micrometer metrics: request count, latency histogram (p50/p95/p99), tokens, cost, cache hit ratio, failovers, breaker state, rate-limited count, all tagged by tenant/provider/model (watch label cardinality).
- Prometheus + Grafana dashboards committed as JSON: *Overview*, *Providers*, *Tenants*, *Cache*.
- OpenTelemetry tracing with spans: auth, rate limit, cache lookup, provider call.
- Structured JSON logs with trace ID and request ID.
- Basic alert rules (provider error rate, p95 latency, breaker open).

**Done when:** a single failing-provider scenario is visible across metrics, traces, and logs.

**Interview talking point:** the four golden signals, why per-tenant labels must be bounded.

### Week 7: AI Incident Analyzer (your differentiator)
**Build**
- Ingestion job: every N minutes, summarize recent `request_logs` + metric snapshots into short "log digest" documents; embed and store in `incident_docs`. Also ingest your `docs/runbooks/*.md`.
- Analyzer endpoint: given a time window, gather (a) aggregated stats, (b) top error types, (c) relevant digests/runbooks via vector search, then ask an LLM (via your own gateway or Spring AI directly) for: summary, probable root cause, evidence, recommended actions.
- Ground the answer: require the model to cite which digest/metric supports each claim; return the citations.
- Guardrails: cap context size, strip secrets/PII from logs before embedding, never let the model execute actions (read-only advice).
- Create an **incident simulator**: scripts that trigger scenarios (provider outage, rate-limit storm, cache poisoning, latency spike) so you can demo the analyzer on demand.
- Evaluate: for each simulated scenario, check whether the analysis names the right cause. Record the results in `docs/benchmarks.md`.

**Done when:** you trigger a provider outage and the analyzer correctly explains it with citations.

**Interview talking points:** RAG chunking choices, hallucination control, why grounding with structured aggregates beats dumping raw logs, evaluation of LLM features.

### Week 8: Hardening, deploy, docs, demo
**Build**
- Security pass: hashed keys, secrets via env/K8s secrets, input size limits, prompt/response log redaction, dependency scan, no PII in cache keys.
- Integration tests with Testcontainers (Postgres + Redis) and WireMock for providers.
- k6 load test; record throughput, p95 latency overhead added by the gateway, cache hit gains, and failover recovery time.
- Helm chart or K8s manifests (Deployment, Service, ConfigMap, Secret, readiness/liveness probes, HPA optional).
- Deploy a live demo (a free/cheap VM, Fly.io, Railway, or a small cloud cluster), or at minimum a one-command `docker compose up`.
- Write the README (see checklist below), 3 ADRs, architecture diagram, and record a 3-minute demo video/GIF.

**Done when:** a stranger can clone, run one command, and see the dashboard and analyzer working.

---

## 9. Stretch plan (weeks 9-11, only after core is done)

### Kafka anomaly detection
- Publish each request event to a `gateway.requests` topic.
- A consumer (Kafka Streams or a simple windowed consumer) computes rolling error rate/latency per tenant+provider and flags anomalies (z-score or EWMA).
- Anomaly events go to `gateway.anomalies`, stored, and optionally trigger the Incident Analyzer automatically.
- Talking points: at-least-once delivery, idempotent consumers, partition key choice, consumer lag.

### React + TypeScript admin dashboard
- Pages: Tenants, API keys, Provider health, Usage/cost, Incidents (with analyzer chat).
- Use Vite, TanStack Query, a chart library, and an OpenAPI-generated typed client.
- Keep it small; Grafana already covers most visuals.

### Smarter routing
- Cost-aware and latency-aware routing, per-tenant model allow-lists, A/B routing.

---

## 10. Testing strategy

| Level | What | Tools |
|---|---|---|
| Unit | Router logic, limiter math, similarity threshold decisions | JUnit 5, Mockito |
| Integration | DB, Redis, Lua scripts, pgvector queries | Testcontainers |
| Contract | Provider adapters against recorded responses | WireMock |
| Chaos | Provider failure, slow responses, Redis down | Mock provider + Toxiproxy (optional) |
| Load | Throughput, rate-limit fairness, cache effect | k6 |
| LLM eval | Cache false-positive rate, analyzer accuracy on simulated incidents | Small labeled datasets in repo |

Target: meaningful coverage on routing, rate limiting, and cache decision logic rather than a vanity percentage.

---

## 11. Metrics to put in your README

Run these and publish the numbers (honest ones, with the test setup described):

- Gateway overhead: p50/p95 added latency vs calling the provider directly.
- Cache: hit rate on your test workload, latency on hit vs miss, estimated cost saved, false-positive rate.
- Failover: time from primary failure to successful response on secondary.
- Rate limiting: fairness across tenants under load.
- Analyzer: accuracy across your simulated incident scenarios.

---

## 12. README checklist

- [ ] One-line pitch and a 3-minute demo GIF/video at the top
- [ ] Architecture diagram and request-flow explanation
- [ ] "Why this exists" and how it differs from LiteLLM/Portkey
- [ ] Quick start: `docker compose up`, sample `curl`, sample Grafana screenshot
- [ ] Feature list with core vs roadmap clearly separated
- [ ] Benchmarks table
- [ ] Design decisions (link to ADRs) and known limitations (being honest here scores points)
- [ ] Security notes
- [ ] How to run tests and load tests

---

## 13. Interview preparation

### Questions you should be able to answer cold
1. Why virtual threads instead of WebFlux? When would you move to reactive, and what would change in the design?
2. How do you fail over a *streaming* response?
3. How does your Lua rate limiter stay atomic, and what happens if Redis dies?
4. How do you rate limit by tokens when output length is unknown?
5. When does a semantic cache return a wrong answer, and how did you measure and reduce that?
6. How do you isolate tenants in the cache, rate limiter, and logs?
7. How do you prevent retry storms and cascading failures?
8. How do you stop the analyzer from hallucinating root causes?
9. How would you scale this to 10x traffic? What is the first bottleneck?
10. What would you change if this had to be multi-region?

### Resume bullets (fill in your real numbers)
- Designed and built a multi-tenant LLM gateway (Java 21, Spring Boot, virtual threads) routing across N providers with circuit-breaker-based failover, achieving X s failover recovery.
- Implemented Redis/Lua token-bucket rate limiting on requests and tokens per tenant, sustaining X req/s with fair isolation across tenants.
- Built a pgvector semantic cache that reduced provider calls by X% at a Y% measured false-positive rate.
- Created a RAG-based incident analyzer over gateway telemetry that correctly diagnosed X of Y simulated outages with cited evidence.
- Instrumented with Prometheus, Grafana and OpenTelemetry; deployed via Docker/Kubernetes with CI on GitHub Actions.

---

## 14. Job search timeline (run in parallel)

| When | Action |
|---|---|
| Week 1 | Update resume, LinkedIn headline ("Backend Engineer | LLM infrastructure"), start a build log |
| Week 3 | Write a short post/blog on failover design; start light applications |
| Week 5 | Post cache benchmark findings; start mock system-design interviews using your own project |
| Week 8 | Publish repo + demo; apply actively; reach out to referrals |
| Ongoing | Also practice DSA and general system design: this project helps, but does not replace them |

---

## 15. Risk management

| Risk | Mitigation |
|---|---|
| Scope creep | Core/stretch split; no stretch before demo is live |
| API cost | Use Mock + Ollama for development; cap spend on real providers |
| Getting stuck on streaming failover | Ship non-streaming failover first, then add streaming |
| Cache correctness worries | Conservative defaults (high threshold, low temperature only) + eval set |
| Burnout/time | Each week ends in a demoable state; skip a stretch rather than the README |

---

## 16. Definition of done

- [ ] `docker compose up` brings up the gateway, Postgres, Redis, Prometheus, Grafana
- [ ] Works with at least two real providers plus the mock
- [ ] Failover, rate limiting, and semantic cache all demonstrable in under 5 minutes
- [ ] Incident Analyzer explains a simulated outage with citations
- [ ] Tests and CI green; load-test results documented
- [ ] README, architecture diagram, 3 ADRs, demo video
- [ ] Live or one-command demo available to share with recruiters
