# LLM Gateway — Project Status
**Stack:** Java 21, Spring Boot 3.3.5, PostgreSQL 16+pgvector, Redis 7, Resilience4j, Micrometer, Prometheus, Docker Compose
**Package root:** `com.gateway.llm_gateway`
**Working dir:** `C:\Users\ashut\OneDrive\Documents\llm-gateway`

---

## DONE

### Phase 0 — Setup
- `docs/architecture.md`, `docs/component-design.md`, `docs/security-and-failure-scenarios.md`, `docs/github-roadmap.md`, `docs/llm-gateway-project-plan.md`
- `docs/adr/001-virtual-threads-vs-webflux.md`
- `docs/openapi.yaml`
- `create-github-issues.sh` (53 issues, 9 milestones via gh CLI)
- Folders: `docs/`, `docs/adr/`, `docs/runbooks/`, `deploy/`, `loadtest/`, `.github/workflows/`

### Phase 1 — Foundation (M1)
- `pom.xml` — Spring Boot 3.3.5, Java 21, Caffeine, Resilience4j 2.2.0, Testcontainers, Micrometer Prometheus, spring-kafka
- `docker-compose.yml` — pgvector/pgvector:pg16 + redis:7-alpine with health checks
- `application.properties` — virtual threads, datasource, redis, flyway, actuator, provider URLs, async pool
- `V1__init_schema.sql` — tables: tenants, api_keys, providers, request_logs + extensions (vector, uuid-ossp) + seed (demo-tenant, demo key SHA-256=47c3491d..., providers: mock/openai/ollama)
- `V2__add_provider_base_url.sql` — adds base_url column to providers
- Entities: `Tenant`, `ApiKey`, `Provider` (has baseUrl), `RequestLog`
- Repositories: `TenantRepository`, `ApiKeyRepository` (findActiveByKeyHashWithTenant), `ProviderRepository`, `RequestLogRepository`
- `TenantContext` — ThreadLocal, cleared in finally
- `ApiKeyService` — SHA-256 hash, Caffeine pos-cache 60s / neg-cache 10s
- `ApiKeyAuthenticationFilter` — Bearer extraction, 401 on fail, sets Spring SecurityContext
- `SecurityConfig` — stateless, permits /actuator/**, filters all else
- `LlmGatewayApplication` — @EnableAsync added
- DTOs: `ChatMessage`, `ChatCompletionRequest`, `ChatCompletionResponse`, `Choice`, `Usage`
- **Demo key:** raw=`lgk_live_demo1234567890abcdef1234567890`, hash=`47c3491d42c02a31549f5f7af207b7f265792b967db02d76056b1bccbb313024`

### Phase 2 — Providers & Streaming (M2)
- `ProviderException` — carries providerName, statusCode, isRetryable (429/5xx=retryable)
- `ProviderAdapter` interface — `complete()`, `stream(SseEmitter)`, `isHealthy()`, `getProviderId()`
- `GatewayProperties` — @ConfigurationProperties for provider URLs, API key, timeouts
- `RestClientConfig` — shared RestClient bean with connect/read timeouts
- `OpenAiRequest` / `OpenAiResponse` — OpenAI wire-format DTOs (snake_case, @JsonProperty)
- `OpenAiProviderAdapter` — sync complete() + SSE stream() (reads "data: " prefix lines), health check via /v1/models, model alias resolution (default-small→gpt-4o-mini)
- `OllamaRequest` / `OllamaResponse` — Ollama wire-format DTOs (options{}, eval_count)
- `OllamaProviderAdapter` — sync + streaming (newline-delimited JSON, no "data:" prefix), health check via GET /
- `MockProviderService` — implements ProviderAdapter, simulates word-by-word SSE with Thread.sleep(100)
- `ProviderRouter` — iterates adapters in Spring-injected order, counts failovers, returns `RouteResult<T>` (Java Record)
- `AsyncUsageLogger` — @Async, saves RequestLog to DB, never crashes app on failure, LogEntry is a Java Record
- `ChatCompletionController` — two @PostMapping on same path: JSON (produces=application/json) + SSE (produces=text/event-stream), measures latency, calls asyncUsageLogger, handles ProviderException → 503
- `AdminTokenAuthenticationFilter` + `AdminTenantController` — constant-time `ROLE_ADMIN` auth on `/admin/**`, tenant CRUD, CSPRNG API key issuance (shown once, stored SHA-256 hashed), revocation with Caffeine cache eviction

**Endpoints live:**
- `POST /v1/chat/completions` (JSON) — requires `Authorization: Bearer <key>`
- `POST /v1/chat/completions` (SSE, `Accept: text/event-stream`) — 2-min SseEmitter timeout
- `POST/GET/PATCH /admin/tenants`, `POST/GET/DELETE /admin/tenants/{id}/keys` — requires `Authorization: Bearer <admin-token>`
- `GET /actuator/health`, `/actuator/metrics`, `/actuator/prometheus` — public

**Tests written:**
- `ApiKeyServiceTest` — positive cache, negative cache, blank key (Mockito, no DB)
- `AdminTenantControllerTest` — tenant creation, CSPRNG key hashing, cache eviction on revoke
- `MockProviderServiceTest` — schema compliance check
- `LlmGatewayApplicationTests` — @Disabled (needs Docker)

### Phase 3 — Routing & Resilience (M3)
- `GatewayProperties` + `application.properties` — `gateway.models.*` aliases (`default-small`, `default-large`, `mock-only`), `gateway.resilience.*`, `gateway.admin.token`
- `LlmGatewayApplication` — `@EnableScheduling` + UTC default timezone
- `ProviderException` — `ErrorCategory` (`TIMEOUT`, `RATE_LIMITED`, `SERVER_ERROR`, `BAD_REQUEST`, `AUTH_CONFIG`, `UNKNOWN`), `retryAfterSeconds`, `isRetrySameProvider()`, `countsTowardCircuitBreaker()`
- `StreamTarget` — enforces pre-first-chunk failover boundary, mid-stream error events, and client-disconnect tracking
- `ProviderAdapter` — `complete(request, upstreamModel)` + `stream(request, upstreamModel, StreamTarget)`
- `ModelAliasResolver` — maps logical aliases to ordered `(provider, model)` list using DB `enabled`/`priority` with static fallback if DB is down
- `ResilienceConfig` — Resilience4j `CircuitBreakerRegistry` (50% over 20 calls, 30s open, 3 half-open), `RetryRegistry` (1 jittered retry on 5xx/timeout), `BulkheadRegistry` (semaphore cap 50, virtual-thread safe)
- `ProviderHealthChecker` — `@Scheduled` probe polling, 429 `Retry-After` backoff window, config error alerts, `/admin/health/providers` view
- `OpenAiProviderAdapter`, `OllamaProviderAdapter` — upstreamModel routing, timeout/429 extraction, `StreamTarget` disconnect & failover hooks
- `MockProviderService` — `ChaosRule` simulation (`latencyMs`, `statusCodeToThrow`, `retryAfterSeconds`, `failMidStream`, `healthy`)
- `ProviderRouter` — Resilience4j Breaker + Bulkhead + Retry + 429 backoff + `X-Gateway-Failovers` tracking
- `AdminTokenAuthenticationFilter` + `SecurityConfig` — constant-time `ROLE_ADMIN` auth isolated to `/admin/**`
- `AdminProviderController` — `GET /admin/providers`, `PATCH /admin/providers/{providerId}`, `GET /admin/health/providers`
- Tests: `ModelAliasResolverTest`, `ProviderRouterChaosTest` (scenarios 1–6, 13, 400), `AdminProviderControllerTest`

---

## TODO

### Phase 4 — Rate Limiting (M4) — NEXT
- [ ] Lua token bucket script for RPM (Redis EVAL, atomic)
- [ ] `RateLimiterService` — calls Redis EVALSHA, returns allowed/remaining
- [ ] TPM reserve-and-reconcile (pre-flight estimate, post-flight correction)
- [ ] `RateLimitFilter` — runs after auth, before router; returns 429 with Retry-After, X-RateLimit-* headers
- [ ] Monthly token budget (Redis counter → Postgres flush via @Scheduled)
- [ ] Redis outage fallback (fail-open with warn log)
- [ ] `docs/adr/002-redis-lua-rate-limit.md`
- [ ] k6 fairness test script in `loadtest/`

### Phase 5 — Semantic Cache (M5)
- [ ] Embedding client (OpenAI text-embedding-3-small or Ollama embed, 200ms timeout fallback)
- [ ] `V3__semantic_cache_table.sql` — semantic_cache with `vector(1536)` + HNSW index
- [ ] `SemanticCacheService` — exact SHA-256 lookup → cosine similarity lookup (pgvector `<=>`)
- [ ] Cache eligibility: temperature ≤ 0.2, stream=false, no tools field
- [ ] `Cache-Control: no-cache` bypass header support
- [ ] Async cache write after response
- [ ] TTL + purge endpoint `DELETE /admin/cache`
- [ ] `X-Cache: HIT/MISS/BYPASS` header
- [ ] `docs/adr/003-semantic-cache-threshold.md` with evaluation dataset results

### Phase 6 — Observability (M6)
- [ ] Micrometer custom metrics: `llm_gateway_requests_total`, `llm_gateway_latency_seconds`, `llm_gateway_token_usage_total`, `llm_gateway_circuit_breaker_state`
- [ ] Bounded tag cardinality (allowlist of model/provider values)
- [ ] Prometheus scrape config in `deploy/prometheus.yml`
- [ ] 4 Grafana dashboard JSON files in `deploy/grafana/dashboards/`
- [ ] Docker Compose: add prometheus + grafana services
- [ ] OpenTelemetry tracing (trace/span IDs in MDC)
- [ ] Structured JSON logging (Logback + logstash-logback-encoder)
- [ ] Alert rules (Prometheus alerting rules YAML)

### Phase 7 — Incident Analyzer (M7)
- [ ] `V4__incident_docs_table.sql` — incident_docs(id, source, content, embedding vector, created_at)
- [ ] `DigestJob` — @Scheduled, groups request_logs by time window, summarizes, embeds, stores in incident_docs
- [ ] Runbook files in `docs/runbooks/` (provider-outage.md, rate-limit-storm.md, cache-problem.md, latency-spike.md)
- [ ] Runbook ingestion into incident_docs on startup
- [ ] `IncidentAnalyzerService` — RAG: nearest digests + runbooks via pgvector, assemble prompt, call LLM, validate citations
- [ ] `POST /admin/incidents/analyze` endpoint
- [ ] PII/secret redaction before embedding
- [ ] 4 incident simulator scripts in `loadtest/`
- [ ] Evaluation: analyzer vs simulated incidents, results in `docs/benchmarks.md`

### Phase 8 — Hardening & Release (M8)
- [ ] Security hardening pass (non-root Dockerfile, secret scan, constant-time key compare)
- [ ] Multi-stage Dockerfile
- [ ] Testcontainers E2E suite (full stack: Postgres + Redis + WireMock)
- [ ] OpenAPI contract tests against `docs/openapi.yaml`
- [ ] k6 load tests (gateway overhead target: p95 < 10ms excluding LLM latency)
- [ ] `docs/benchmarks.md` with real numbers
- [ ] Kubernetes manifests or Helm chart in `deploy/k8s/`
- [ ] Final README with quickstart, curl examples, architecture diagram
- [ ] `.env.example` file

### Phase 9 — Stretch (optional, after Phase 8)
- [ ] Kafka anomaly detection consumer
- [ ] Auto-trigger analyzer from anomaly alerts
- [ ] React admin dashboard
- [ ] Cost-aware routing

---

## Key Config Values
```
Demo API key (raw):  lgk_live_demo1234567890abcdef1234567890
Demo API key hash:   47c3491d42c02a31549f5f7af207b7f265792b967db02d76056b1bccbb313024
Admin token (dev):   lgk_admin_dev_token (env ADMIN_TOKEN)
DB:                  jdbc:postgresql://localhost:5433/llm_gateway  user=postgres pass=postgres
Redis:               localhost:6379
OpenAI key:          env var OPENAI_API_KEY
Ollama:              http://localhost:11434
```

## File Structure (src/main/java)
```
com.gateway.llm_gateway
├── LlmGatewayApplication.java          (@SpringBootApplication @EnableAsync @EnableScheduling)
├── auth/
│   ├── AdminTokenAuthenticationFilter.java (constant-time ROLE_ADMIN on /admin/**)
│   ├── ApiKeyAuthenticationFilter.java
│   ├── ApiKeyService.java               (SHA-256 + Caffeine)
│   └── TenantContext.java               (ThreadLocal)
├── config/
│   ├── GatewayProperties.java           (@ConfigurationProperties prefix=gateway)
│   ├── ResilienceConfig.java            (CircuitBreaker, Retry, Bulkhead registries)
│   ├── RestClientConfig.java            (RestClient bean with timeouts)
│   └── SecurityConfig.java
├── controller/
│   ├── AdminProviderController.java     (/admin/providers, /admin/health/providers)
│   ├── AdminTenantController.java       (/admin/tenants, /admin/tenants/{id}/keys)
│   └── ChatCompletionController.java    (JSON + SSE dual endpoints)
├── dto/
│   ├── ChatCompletionRequest/Response, ChatMessage, Choice, Usage
├── entity/
│   ├── Tenant, ApiKey, Provider (has baseUrl), RequestLog
├── logging/
│   └── AsyncUsageLogger.java            (@Async, LogEntry record)
├── provider/
│   ├── ModelAliasResolver.java          (alias -> ordered Provider/Model targets)
│   ├── ProviderAdapter.java             (interface)
│   ├── ProviderException.java           (ErrorCategory + RetryAfter)
│   ├── ProviderHealthChecker.java       (@Scheduled polling + 429 backoff)
│   ├── ProviderRouter.java              (Resilience4j + failover + RouteResult<T>)
│   ├── StreamTarget.java                (pre-chunk-1 failover + disconnect guard)
│   ├── MockProviderService.java         (ProviderAdapter + ChaosRule)
│   ├── openai/
│   │   ├── OpenAiProviderAdapter.java
│   │   ├── OpenAiRequest.java
│   │   └── OpenAiResponse.java
│   └── ollama/
│       ├── OllamaProviderAdapter.java
│       ├── OllamaRequest.java
│       └── OllamaResponse.java
└── repository/
    ├── TenantRepository, ApiKeyRepository, ProviderRepository, RequestLogRepository
```
