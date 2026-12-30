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

### Phase 4 — Rate Limiting (M4)
- `scripts/token_bucket_acquire.lua`, `scripts/token_bucket_reconcile.lua`, `scripts/monthly_budget_increment.lua` — atomic Redis Lua scripts using server `TIME` and `{tenantId}` hash tags
- `V3__tenant_monthly_usage.sql` + `TenantMonthlyUsage` / `TenantMonthlyUsageId` / `TenantMonthlyUsageRepository` — PostgreSQL monthly token persistence with idempotent `GREATEST()` upserts
- `TokenEstimator` — prompt + `max_tokens` pre-flight estimation and streamed character fallback estimation
- `RateLimitDecision` / `RateLimitReservation` — idempotent once-only reservation and rejection metadata
- `LocalRateLimiterFallback` — conservative per-instance Caffeine + `ReentrantLock` token bucket activated during Redis outages
- `MonthlyBudgetService` — Redis counter `budget:{tenantId}:{yyyyMM}` with DB hydration and `@Scheduled` Postgres flush
- `RateLimiterService` — Redis `EVALSHA` RPM + TPM reserve-and-reconcile, RPM rollback on TPM deny, cache-hit/failure refunds, and Redis fail-open fallback
- `CachedBodyHttpServletRequest` + `RateLimitFilter` — size-bounded repeatable-read body wrapper (`413` guard), Jakarta Bean Validation prior to rate limiting, `429` (`rate_limit_exceeded` / `quota_exceeded`) with `Retry-After` and `X-RateLimit-*` headers
- `ChatCompletionController`, `ChatCompletionRequest`, `StreamTarget`, `OpenAiProviderAdapter`, `OllamaProviderAdapter` — snake_case `@JsonProperty` support, post-flight TPM reconciliation, and streaming token accounting
- `ApiKeyService` + `AdminTenantController` — immediate cache eviction on `PATCH /admin/tenants/{id}`
- `docs/adr/002-redis-lua-rate-limit.md` + `loadtest/rate-limit-fairness.js` (3-tenant k6 fairness test)
- Tests: `TokenEstimatorTest`, `LocalRateLimiterFallbackTest`, `MonthlyBudgetServiceTest`, `RateLimiterServiceTest`, `RateLimitFilterWebTest`, `RateLimiterRedisIntegrationTest` (with `src/test/resources/docker-java.properties` setting `api.version=1.44` for Docker Engine 29+)

### Phase 5 — Semantic Cache (M5)
- `V4__semantic_cache_table.sql` — `semantic_cache` table with `vector(1536)`, `(tenant_id, model, prompt_hash)` unique index, `expires_at` index, and HNSW `vector_cosine_ops` index
- `EmbeddingClient` — OpenAI (`text-embedding-3-small`), Ollama (`nomic-embed-text`), and deterministic local feature-hashed fallback (`auto`) with 200ms timeout degrading to cache miss
- `CacheLookupResult` & `SemanticCacheService` — cache eligibility rules (`temperature <= 0.3`, `stream=false`, no `tools`/`tool_choice`, `Cache-Control: no-cache` bypass, PII/secret guard), exact SHA-256 lookup → pgvector HNSW cosine lookup (`<=>`), 150ms lookup budget, `@Async` write on `finish_reason=stop`, TTL expiration, and purge/stats queries
- `ChatCompletionController` — cache lookup before provider routing, full TPM reservation refund on `HIT`, `X-Cache` (`HIT`/`MISS`/`BYPASS`) & `X-Cache-Similarity` headers, `X-Gateway-Provider` omitted on `HIT`, `cacheHit=true` usage logging, and async cache population on `MISS`
- `AdminCacheController` — `DELETE /admin/cache` (global or `?tenantId=...`) and `GET /admin/cache/stats` under `/admin/**` (`ROLE_ADMIN`)
- `docs/adr/003-semantic-cache-threshold.md` — 104-pair threshold evaluation documenting 100.00% precision / 0.00% FPR at `0.95`
- Tests: `SemanticCacheServiceTest`, `AdminCacheControllerTest`, `SemanticCacheThresholdEvalTest`, `SemanticCachePostgresIntegrationTest`

### Phase 6 — Observability (M6)
- `pom.xml` & `application.properties` — `micrometer-tracing-bridge-otel`, `opentelemetry-exporter-otlp`, `logstash-logback-encoder`, OTel sampling & Prometheus histogram config
- `GatewayMetricsService` — bounded-cardinality Micrometer metrics (`llm_gateway_requests_total`, `llm_gateway_latency_seconds`, `llm_gateway_token_usage_total`, `llm_gateway_circuit_breaker_state`, `gateway_failovers_total`, `gateway_cost_usd_total`)
- `GatewayTracing` & `ObservabilityFilter` — OTel child spans (`auth`, `rate_limit`, `cache_lookup`, `provider_call`, `cache_write`), MDC (`requestId`, `traceId`, `spanId`, `tenant`), and `X-Request-Id` / `X-Trace-Id` headers
- `logback-spring.xml` — structured JSON logs (`LogstashEncoder`) with MDC fields (plus optional `plain` profile)
- `deploy/prometheus.yml`, `deploy/alert-rules.yml`, `deploy/grafana/provisioning/**`, 4 Grafana dashboards (`01-gateway-overview.json`, `02-provider-resilience.json`, `03-rate-limit-and-tokens.json`, `04-semantic-cache.json`), and `docker-compose.yml` (`prometheus` + `grafana` services)
- Tests: `GatewayMetricsServiceTest`, `ObservabilityFilterTest`, `ObservabilityArtifactsValidationTest`

### Phase 7 — Incident Analyzer (M7)
- `V5__incident_docs_table.sql` — `incident_docs` table with `(source, reference_id)` unique index and HNSW `vector_cosine_ops` index
- `SensitiveDataRedactor` — redacts emails, cards, phone numbers, bearer tokens, API key prefixes, and prompt-injection directives before embedding/storage
- Runbooks (`docs/runbooks/`): `provider-outage.md`, `rate-limit-storm.md`, `cache-problem.md`, `latency-spike.md`
- `RunbookIngestionService` — startup chunking, redaction, embedding, and idempotent upsert into `incident_docs`
- `DigestJob` — `@Scheduled` aggregation of `request_logs` (no raw prompts/responses), p95 latency, redaction, embedding, and upsert as `log_digest`
- `IncidentDtos` & `IncidentAnalyzerService` — read-only RAG pipeline with untrusted-data prompt framing, strict JSON + citation allowlist validation, 1 retry on failure, grounded local synthesis fallback, and `ask(...)`
- `AdminIncidentController` — `POST /admin/incidents/analyze`, `POST /admin/incidents/ask`, `POST /admin/incidents/digests/run` (`ROLE_ADMIN`)
- 4 k6 simulator scripts in `loadtest/`: `sim-provider-outage.js`, `sim-rate-limit-storm.js`, `sim-cache-problem.js`, `sim-latency-spike.js`
- Tests: `SensitiveDataRedactorTest`, `IncidentAnalyzerServiceTest`, `AdminIncidentControllerTest`, `IncidentAnalyzerPostgresIntegrationTest` (4/4 scenarios matched with valid citations)

### Phase 8 — Hardening & Release (M8)
- Security hardening: `SecurityHardeningConfig` (Jackson nesting depth limit), `FailedAuthRateLimiter` (per-IP 429 throttle in `ApiKeyAuthenticationFilter`), `gateway.cache.disabled-tenants` switch, graceful shutdown (`server.shutdown=graceful`), `AUDIT` logging across admin controllers, `/admin/cache` + `/admin/cache/stats` synced to `docs/openapi.yaml`
- `Dockerfile` (multi-stage non-root UID `10001` with `HEALTHCHECK`), `.dockerignore`, `.env.example`
- `.github/workflows/ci.yml` (Maven tests + build, gitleaks secret scan, Trivy FS & container scan)
- Kubernetes manifests in `deploy/k8s/`: `namespace.yaml`, `configmap.yaml`, `secret.example.yaml`, `deployment.yaml`, `service.yaml`, `networkpolicy.yaml`
- `loadtest/gateway-overhead.js`, `docs/benchmarks.md`, updated `README.md`
- Tests: `OpenApiContractTest`, `TenantIsolationAndSecurityTest`, `GatewayFullStackE2ETest` (real `pgvector/pgvector:pg16` + `redis:7-alpine`)

### Phase 9 — Stretch (COMPLETE)
- `UsageEvent`, `AnomalyAlert`, `UsageEventPublisher` (wired into `AsyncUsageLogger`), `AnomalyDetectionService` (sliding window for `ERROR_BURST`, `RATE_LIMIT_STORM`, `LATENCY_SPIKE`, `COST_SPIKE`, per-type cooldown throttling, Micrometer `gateway.anomaly.alerts`), `UsageAnomalyKafkaConsumer` (`@ConditionalOnProperty("gateway.kafka.enabled")`)
- Auto-triggered incident analysis: `AnomalyDetectionService` invokes `DigestJob.generateDigest(...)` + `IncidentAnalyzerService.analyze(...)` and attaches the grounded `IncidentAnalysis` to each alert
- `AdminAnomalyController` — `GET /admin/anomalies`, `POST /admin/anomalies/simulate`, `DELETE /admin/anomalies` (`ROLE_ADMIN`)
- Cost-aware routing: `ModelAliasResolver` + `ProviderRouter` + `ChatCompletionController` support `gateway.routing.strategy=cost|priority` and per-request `X-Gateway-Routing-Strategy: cost|priority`
- Optional KRaft Kafka broker in `docker-compose.yml` under `profiles: ["kafka"]`
- Monorepo split into `server/` (Spring Boot 3.3.5 + Java 21 + `RepoPaths` test helper + updated `server/Dockerfile`) and `client/` (feature-sliced React + TypeScript + Tailwind + React Router + TanStack Query + React Hook Form/Zod + Recharts + OpenAPI typegen + Vitest/RTL + ESLint/Prettier + non-root Nginx `client/Dockerfile` + `deploy/k8s/client-*.yaml` + `ingress.yaml` + path-filtered CI)
- Tests: `AnomalyDetectionServiceTest`, `CostAwareRoutingTest`, `AdminAnomalyControllerTest`

---

## Feature Implementation Audit Matrix (Source of Truth — Last Audited 2026-12-21)

Use this table as persistent memory so future sessions do **not** need to re-audit every file.

| Area | Feature / Endpoint | Status | Location / Notes |
|---|---|---|---|
| **Data Plane** | `POST /v1/chat/completions` (JSON + `Idempotency-Key`) | DONE | `ChatCompletionController` + `IdempotencyService` (Redis `SET NX EX`, `409`/`422`/replay refund) |
| **Data Plane** | `POST /v1/chat/completions` (SSE streaming) | DONE | `ChatCompletionController` + `StreamTarget` |
| **Data Plane** | `POST /v1/embeddings` | DONE | `server/.../controller/EmbeddingsController.java`, `EmbeddingsControllerTest`, Playground Embeddings mode |
| **Data Plane** | `GET /v1/models` | DONE | `server/.../controller/ModelsController.java` (`AdminSystemAndModelsTest`) |
| **Admin System** | `GET /admin/system/info` & `GET /admin/usage/summary` | DONE | `AdminSystemController`, `TenantUsageService.getGlobalUsageReport` |
| **Admin Providers** | `POST /admin/providers/{id}/reset` | DONE | `AdminProviderController` + `ProviderHealthChecker.resetProvider` |
| **Auth & Security** | SHA-256 + Caffeine API keys, CSPRNG, revocation | DONE | `ApiKeyService`, `AdminTenantController` |
| **Auth & Security** | Constant-time `ROLE_ADMIN` token on `/admin/**` | DONE | `AdminTokenAuthenticationFilter` |
| **Auth & Security** | Per-IP failed-auth `429` throttle & JSON nesting limit | DONE | `FailedAuthRateLimiter`, `SecurityHardeningConfig` |
| **Auth & Security** | Uniform `GlobalExceptionHandler` & `AUDIT` logs | DONE | `GlobalExceptionHandler`, admin controllers |
| **Routing & Resilience** | OpenAI / Ollama / Mock adapters, aliases, cost routing | DONE | `ModelAliasResolver` (5s cached), `ProviderRouter` |
| **Routing & Resilience** | Resilience4j CB, jittered Retry, Bulkhead, 429 backoff | DONE | `ResilienceConfig`, `ProviderHealthChecker` |
| **Rate Limiting** | Redis Lua RPM/TPM reserve & reconcile + monthly budget | DONE | `scripts/*.lua`, `RateLimiterService`, `MonthlyBudgetService` |
| **Rate Limiting** | Redis outage local fallback + 429/413/Retry-After | DONE | `LocalRateLimiterFallback`, `RateLimitFilter` |
| **Semantic Cache** | `pgvector` HNSW, SHA-256 -> cosine >= `0.95`, PII guard | DONE | `SemanticCacheService` (reuses `SensitiveDataRedactor`), `EmbeddingClient` |
| **Semantic Cache** | `Cache-Control: no-cache`, `disabledTenants`, TTL, async write | DONE | `SemanticCacheService`, `DataRetentionJob` |
| **Semantic Cache** | `DELETE /admin/cache` & `GET /admin/cache/stats` | DONE | `AdminCacheController` |
| **Observability** | Bounded Micrometer metrics, OTel spans/MDC, Logstash JSON | DONE | `GatewayMetricsService`, `GatewayTracing`, `ObservabilityFilter`, `logback-spring.xml` |
| **Observability** | Prometheus config, 5 alerts, 4 Grafana dashboards | DONE | `deploy/prometheus.yml`, `deploy/alert-rules.yml`, `deploy/grafana/**` |
| **Incident Analyzer** | `V5` `incident_docs`, redactor, 4 runbooks, `DigestJob` | DONE | `SensitiveDataRedactor`, `RunbookIngestionService`, `DigestJob` |
| **Incident Analyzer** | `POST /admin/incidents/analyze`, `/ask`, `/digests/run` | DONE | `AdminIncidentController` (all 3 synced in `docs/openapi.yaml`) |
| **Incident Analyzer** | 4 k6 simulators + 4/4 RAG eval | DONE | `loadtest/sim-*.js`, `docs/benchmarks.md` |
| **Admin Tenants** | `POST/GET/PATCH /admin/tenants`, `POST/GET/DELETE .../keys` | DONE | `AdminTenantController` |
| **Admin Tenants** | `GET /admin/tenants/{tenantId}/usage` | DONE | `TenantUsageService`, `AdminTenantController`, `TenantUsageTest`, `TenantUsageModal` (Recharts) |
| **Admin Providers** | `GET /admin/providers`, `PATCH /admin/providers/{id}`, `GET /admin/health/providers` | DONE | `AdminProviderController` |
| **Stretch (Phase 9)** | Kafka usage producer, anomaly consumer (watermark), auto-analyze | DONE | `UsageEventPublisher`, `UsageAnomalyKafkaConsumer`, `AnomalyDetectionService` |
| **Stretch (Phase 9)** | `GET/DELETE /admin/anomalies`, `POST /admin/anomalies/simulate` | DONE | `AdminAnomalyController` |
| **Stretch (Phase 9)** | Cost-aware routing (`X-Gateway-Routing-Strategy: cost\|priority`) | DONE | `ModelAliasResolver`, `ProviderRouter`, `ChatCompletionController` |
| **Frontend (`client/`)** | Feature-sliced React + TS + Tailwind + Router + Query + RHF/Zod + Recharts + OpenAPI types | DONE | Centralized `gatewayApi` + `queryKeys` + `Form.tsx`, live health/links/config/models across all 8 pages, split `TenantsPage` (`TenantFormModal`, `TenantKeysPanel`), SSE delta parser in `playgroundClient.ts`, `TenantUsageModal` |
| **Frontend (`client/`)** | Vitest + RTL tests (`9/9` files / `11/11` tests) + lazy routes | DONE | `client/src/test/*.test.tsx`, `client/Dockerfile`, `client/nginx.conf` |
| **Release & Docs** | Non-root Dockerfiles, K8s manifests + Ingress + NetPol, CI workflow | DONE | `server/Dockerfile`, `client/Dockerfile`, `deploy/k8s/`, `.github/workflows/ci.yml` |
| **Release Extras** | Swagger UI (`springdoc-openapi`) in non-prod profiles | DONE | `OpenApiSpecController` (`@Profile("!prod")`), `application.properties`, `OpenApiContractTest` (`25/25` ops) |
| **Release Extras** | Live `gateway-overhead.js` k6 numbers & demo video/GIF | **PENDING** | Script exists in `loadtest/gateway-overhead.js` (`k6` not installed locally) |

### Known Minor Follow-Ups (Code / Ops Notes)
- ~~`X-Request-Id` header appended twice on `/v1/chat/completions`~~ — **FIXED** (`ChatCompletionController` checks `httpResponse.getHeader("X-Request-Id") == null`; verified single header live).
- ~~OTLP exporter `localhost:4318` connection refused warnings~~ — **FIXED** (`spring.autoconfigure.exclude=...OtlpAutoConfiguration` in `application.properties`; trace/span IDs preserved in logs).
- ~~`NoResourceFoundException` returned `500` instead of `404`~~ — **FIXED** in `GlobalExceptionHandler`.
- Production deployment still requires disabling `mock` provider + demo key from `V1__init_schema.sql`; `SPRING_PROFILES_ACTIVE=prod` now auto-applies `application-prod.properties` (Swagger/api-docs off, health details restricted) and `ProductionSafetyGuard` fails fast if `ADMIN_TOKEN` is weak or default. `server.forward-headers-strategy=framework` and K8s `readiness`/`liveness` probes are now enabled.

---

## TODO

All planned phases (`Phase 0` through `Phase 9`) and all code-level gaps across `server/` and `client/` are complete (`21/21` OpenAPI operations implemented and contract-tested):
- [x] `POST /v1/embeddings` endpoint
- [x] `GET /admin/tenants/{tenantId}/usage` reporting endpoint
- [x] Document `POST /admin/incidents/digests/run` in `docs/openapi.yaml`
- [x] Swagger UI (`springdoc-openapi`) for non-prod profiles
- [x] Minor fixes: deduplicate `X-Request-Id` header, silence unused OTLP export warnings, map `NoResourceFoundException` to `404`
- [ ] Live k6 run numbers for `loadtest/gateway-overhead.js` + demo GIF/video (`k6` not installed locally)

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
│   ├── AdminAnomalyController.java      (/admin/anomalies)
│   ├── AdminCacheController.java        (/admin/cache, /admin/cache/stats)
│   ├── AdminIncidentController.java     (/admin/incidents/analyze, /ask, /digests/run)
│   ├── AdminProviderController.java     (/admin/providers, /admin/health/providers, /reset)
│   ├── AdminSystemController.java       (/admin/system/info, /admin/usage/summary)
│   ├── AdminTenantController.java       (/admin/tenants, /keys, /usage)
│   ├── ChatCompletionController.java    (JSON + SSE dual endpoints + idempotency)
│   ├── EmbeddingsController.java        (POST /v1/embeddings)
│   ├── GlobalExceptionHandler.java      (uniform error envelope + 404 mapping)
│   ├── ModelsController.java            (GET /v1/models)
│   └── OpenApiSpecController.java       (@Profile("!prod") /openapi.yaml)
├── dto/
│   ├── ChatCompletionRequest/Response, ChatMessage, Choice, Usage
├── entity/
│   ├── Tenant, ApiKey, Provider (has baseUrl), RequestLog, TenantMonthlyUsage, TenantMonthlyUsageId
├── idempotency/
│   └── IdempotencyService.java          (Redis SET NX EX per-tenant replay/409/422)
├── logging/
│   ├── AsyncUsageLogger.java            (@Async, LogEntry record)
│   ├── DataRetentionJob.java            (@Scheduled TTL batch cleanup)
│   └── TenantUsageService.java          (bucketed usage & p95 latency reporting)
├── ratelimit/
│   ├── CachedBodyHttpServletRequest.java (size-bounded repeatable body wrapper)
│   ├── LocalRateLimiterFallback.java    (Caffeine + ReentrantLock Redis outage fallback)
│   ├── MonthlyBudgetService.java        (Redis counter + @Scheduled Postgres flush)
│   ├── RateLimitDecision.java           (decision record)
│   ├── RateLimitFilter.java             (413/400/429 enforcement + X-RateLimit-* headers)
│   ├── RateLimitReservation.java        (once-only TPM reservation handle)
│   ├── RateLimiterService.java          (EVALSHA RPM/TPM acquire + reconcile + rollback)
│   └── TokenEstimator.java              (prompt + max_tokens + stream estimation)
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
    ├── TenantRepository, ApiKeyRepository, ProviderRepository, RequestLogRepository, TenantMonthlyUsageRepository
```
