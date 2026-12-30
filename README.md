# LLM Gateway

[![CI](https://github.com/Ashutosh-1012/tokentoll/actions/workflows/ci.yml/badge.svg)](https://github.com/Ashutosh-1012/tokentoll/actions/workflows/ci.yml)

> Multi-tenant LLM gateway built with **Java 21 (Virtual Threads)**, **Spring Boot 3.3.5**, **PostgreSQL 16 + pgvector**, **Redis 7**, **Resilience4j**, **Micrometer / OpenTelemetry**, **Prometheus**, and **Grafana**.

---

## Architecture

```text
Client Apps (Bearer API Key)
        │
        ▼
┌──────────────────────────────────────────────────────────────────────┐
│                        LLM Gateway (Spring Boot 3.3)                 │
│                                                                      │
│  ObservabilityFilter (requestId / OTel traceId / spanId / MDC)       │
│        ▼                                                             │
│  ApiKeyAuthenticationFilter (SHA-256 + Caffeine + IP brute-force)    │
│        ▼                                                             │
│  RateLimitFilter (1MB body cap, validation, Redis Lua RPM/TPM/budget)│
│        ▼                                                             │
│  ChatCompletionController (JSON + SSE Streaming)                     │
│        ├── SemanticCacheService (exact SHA-256 + pgvector HNSW)      │
│        └── ProviderRouter (Resilience4j CB, Retry, Bulkhead)         │
│               ├── OpenAiProviderAdapter                              │
│               ├── OllamaProviderAdapter                              │
│               └── MockProviderService (ChaosRule testing)            │
└───────┬────────────────────────┬─────────────────────────┬───────────┘
        │                        │                         │
        ▼                        ▼                         ▼
   Redis 7             PostgreSQL 16 + pgvector       Prometheus & Grafana
 (Lua token buckets,   (tenants, keys, request_logs,  (bounded metrics,
  monthly budgets)      semantic_cache, incident_docs) 4 dashboards, alerts)

Admin Plane (/admin/**, constant-time ROLE_ADMIN token):
  • Tenants & CSPRNG API Keys   • Providers & Health   • Cache Purge/Stats
  • Read-only RAG Incident Analyzer (Digests + Runbooks + Citation Validation)
```

---

## Features Implemented (Phases 0 – 9)

- **Multi-Tenant Auth & Admin Separation:** CSPRNG `lgk_live_*` keys stored as SHA-256 hashes, positive/negative Caffeine caches, per-IP failed-auth throttling (`429`, proxy-safe via `server.forward-headers-strategy=framework`), constant-time `ROLE_ADMIN` token on `/admin/**`, structured `AUDIT` logs, and fail-fast `ProductionSafetyGuard` (`@Profile("prod")`).
- **Idempotency & Data Plane APIs:** OpenAI-compatible `POST /v1/chat/completions` (JSON + SSE streaming), `POST /v1/embeddings`, and `GET /v1/models`. Per-tenant Redis `Idempotency-Key` support (`SET NX EX`) with safe replay (`X-Idempotency-Replayed: true`, TPM refund), payload-mismatch rejection (`422`), and concurrent conflict handling (`409`).
- **Routing, Streaming & Resilience:** Logical model aliases (`default-small`, `default-large`, `mock-only`), OpenAI/Ollama/Mock adapters, Resilience4j circuit breaker + jittered retry + semaphore bulkhead, `429` `Retry-After` backoff, pre-first-chunk SSE failover boundary (`StreamTarget`), and operator breaker reset (`POST /admin/providers/{id}/reset`).
- **Rate Limiting & Budgets:** Atomic Redis Lua token buckets (RPM + TPM reserve-and-reconcile using Redis `TIME`), monthly token budget flush to Postgres, `LocalRateLimiterFallback` during Redis outages.
- **Semantic Cache:** `pgvector` HNSW cosine index, exact SHA-256 → semantic similarity (`>= 0.95`, `0.00%` FPR on 104-pair eval), PII/secret guard, `Cache-Control: no-cache`, per-tenant `disabledTenants` switch, `200ms`/`150ms` timeout degradation, TPM refunds on `HIT`, `DELETE /admin/cache`, and live policy inspection via `GET /admin/cache/stats`.
- **Observability & Admin APIs:** Bounded-cardinality Micrometer metrics (`llm_gateway_requests_total`, `llm_gateway_latency_seconds`, `llm_gateway_token_usage_total`, `llm_gateway_circuit_breaker_state`, `gateway_failovers_total`, `gateway_cost_usd_total`), OpenTelemetry tracing spans & MDC IDs, Logstash JSON logs, Prometheus scrape + 5 alert rules, 4 auto-provisioned Grafana dashboards, K8s `readiness`/`liveness` probes, `GET /admin/system/info`, `GET /admin/usage/summary`, and `GET /admin/tenants/{id}/usage`.
- **RAG Incident Analyzer:** Flyway `V5` `incident_docs`, PII/secret/prompt-injection redaction (`SensitiveDataRedactor`), startup ingestion of 4 runbooks (`docs/runbooks/*.md`), `@Scheduled` `DigestJob`, read-only `POST /admin/incidents/analyze`, `/ask`, & `/digests/run` with strict JSON + citation allowlist validation and 1 retry.
- **Hardening & Release:** Non-root multi-stage Dockerfiles (`server/Dockerfile` UID `10001`, `client/Dockerfile` Nginx), `application-prod.properties`, Jackson JSON nesting depth limit, graceful shutdown, hardened Kubernetes manifests (`deploy/k8s/`), GitHub Actions CI (`.github/workflows/ci.yml`: tests, gitleaks, Trivy), `25/25` OpenAPI contract test, Swagger UI (non-prod), and full-stack Testcontainers E2E suite.
- **Stretch (Phase 9):** Kafka usage event producer & anomaly detection consumer (`ERROR_BURST`, `RATE_LIMIT_STORM`, `LATENCY_SPIKE`, `COST_SPIKE`), cooldown-throttled auto-triggered RAG incident analysis (`/admin/anomalies`), cost-aware routing (`X-Gateway-Routing-Strategy: cost|priority`), and feature-sliced React 18 + TypeScript Admin Console (`client/`).

---

## Quickstart

### 1. Copy environment variables
```bash
cp .env.example .env
```

### 2. Start PostgreSQL (pgvector), Redis, Prometheus, and Grafana
```bash
docker compose up -d
```

### 3. Run the Backend (`server/`)
```bash
cd server
./mvnw spring-boot:run
```
(Windows PowerShell: `cd server; .\mvnw.cmd spring-boot:run`)

### 4. Run the Frontend (`client/`) & Optional Kafka
```bash
# React + TypeScript Admin Console (http://localhost:5173)
cd client
npm install
npm run gen:api   # optional: regenerate OpenAPI types from ../docs/openapi.yaml
npm run dev

# Full containerized stack (postgres, redis, prometheus, grafana, server, client)
docker compose --profile app up -d --build

# Optional KRaft Kafka broker
docker compose --profile kafka up -d kafka
KAFKA_ENABLED=true ./mvnw -f server/pom.xml spring-boot:run
```

Endpoints:
- Admin Console UI: `http://localhost:5173` (dev token: `lgk_admin_dev_token`)
- Swagger UI (non-prod): `http://localhost:5173/swagger-ui.html`
- Gateway API: `http://localhost:8080/v1/chat/completions`, `/v1/embeddings`, `/v1/models`
- Health probes & Prometheus metrics: `http://localhost:8080/actuator/health/readiness`, `/actuator/health/liveness`, `/actuator/prometheus`
- Prometheus UI: `http://localhost:9090`
- Grafana Dashboards: `http://localhost:3000` (auto-provisioned under folder **LLM Gateway**)

---

## Example `curl` Commands

### Non-streaming chat completion with Idempotency-Key (using seeded dev key)
```bash
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer lgk_live_demo1234567890abcdef1234567890" \
  -H "Idempotency-Key: req-demo-001" \
  -H "Content-Type: application/json" \
  -d '{"model":"mock-only","temperature":0,"messages":[{"role":"user","content":"What is the capital of France?"}]}'
```

### Streaming SSE completion
```bash
curl -N -X POST http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer lgk_live_demo1234567890abcdef1234567890" \
  -H "Accept: text/event-stream" \
  -H "Content-Type: application/json" \
  -d '{"model":"mock-only","stream":true,"messages":[{"role":"user","content":"Stream a short response"}]}'
```

### Run Incident Analyzer (`ROLE_ADMIN`)
```bash
curl -X POST http://localhost:8080/admin/incidents/analyze \
  -H "Authorization: Bearer lgk_admin_dev_token" \
  -H "Content-Type: application/json" \
  -d '{"from":"2026-12-20T00:00:00Z","to":"2026-12-20T23:59:59Z"}'
```

### Purge Semantic Cache (`ROLE_ADMIN`)
```bash
curl -X DELETE http://localhost:8080/admin/cache \
  -H "Authorization: Bearer lgk_admin_dev_token"
```

---

## Testing & Load Tests

```bash
# Backend (server/): unit, contract, security, evaluation, and Testcontainers suites
cd server && ./mvnw test

# Frontend (client/): lint, strict typecheck, Vitest unit tests, and production build
cd client && npm run lint && npm run typecheck && npm test && npm run build

# k6 fairness & gateway overhead benchmarks
k6 run loadtest/rate-limit-fairness.js
k6 run loadtest/gateway-overhead.js

# Incident simulators
k6 run loadtest/sim-provider-outage.js
k6 run loadtest/sim-rate-limit-storm.js
k6 run loadtest/sim-cache-problem.js
k6 run loadtest/sim-latency-spike.js
```

See [docs/benchmarks.md](docs/benchmarks.md), [docs/openapi.yaml](docs/openapi.yaml), and [docs/adr/](docs/adr/).

---

## Deployment (Kubernetes)

Hardened manifests live in `deploy/k8s/` (non-root `10001`, `readOnlyRootFilesystem: true`, dropped capabilities, startup/readiness/liveness probes, graceful shutdown, and egress-restricted `NetworkPolicy`):

```bash
kubectl apply -f deploy/k8s/namespace.yaml
kubectl apply -f deploy/k8s/configmap.yaml
# Replace placeholders in secret.example.yaml via your secret manager first
kubectl apply -f deploy/k8s/deployment.yaml
kubectl apply -f deploy/k8s/service.yaml
kubectl apply -f deploy/k8s/client-deployment.yaml
kubectl apply -f deploy/k8s/client-service.yaml
kubectl apply -f deploy/k8s/ingress.yaml
kubectl apply -f deploy/k8s/networkpolicy.yaml
```
