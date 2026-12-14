#!/usr/bin/env bash
# create-github-issues.sh
# Creates milestones, labels, and issues for the Multi-Tenant LLM Gateway.
# Requires GitHub CLI (`gh`) authenticated with repository write access (`gh auth login`).

set -euo pipefail

echo "==> Checking GitHub CLI..."
if ! command -v gh &> /dev/null; then
    echo "Error: gh CLI is not installed. Please install it from https://cli.github.com/"
    exit 1
fi

if ! gh auth status &> /dev/null; then
    echo "Error: gh CLI is not authenticated. Run 'gh auth login' first."
    exit 1
fi

echo "==> Creating Labels..."
declare -A LABELS=(
    ["feature"]="a2eeef"
    ["test"]="d73a4a"
    ["docs"]="0075ca"
    ["infra"]="cfd3d7"
    ["security"]="e11d21"
    ["stretch"]="d4c5f9"
    ["gateway"]="1d76db"
    ["auth"]="5319e7"
    ["database"]="0e8a16"
    ["providers"]="fbca04"
    ["routing"]="c2e0c6"
    ["ratelimit"]="f9d0c4"
    ["cache"]="bfd4f2"
    ["observability"]="c5def5"
    ["analyzer"]="006b75"
    ["devops"]="5319e7"
    ["api"]="bfdadc"
    ["P0"]="b60205"
    ["P1"]="d93f0b"
    ["P2"]="0e8a16"
)

for label in "${!LABELS[@]}"; do
    color="${LABELS[$label]}"
    gh label create "$label" --color "$color" --force || true
done

echo "==> Creating Milestones..."
declare -A MILESTONES=(
    ["M1 Foundation"]="2026-11-22"
    ["M2 Providers and streaming"]="2026-12-06"
    ["M3 Routing and resilience"]="2026-12-13"
    ["M4 Rate limiting"]="2026-12-20"
    ["M5 Semantic cache"]="2026-12-27"
    ["M6 Observability"]="2027-01-03"
    ["M7 Incident analyzer"]="2027-01-17"
    ["M8 Hardening and release"]="2027-01-24"
    ["M9 Stretch"]="2027-02-14"
)

for ms in "${!MILESTONES[@]}"; do
    due="${MILESTONES[$ms]}"
    gh api repos/:owner/:repo/milestones -f title="$ms" -f due_on="${due}T23:59:59Z" || true
done

create_issue() {
    local title="$1"
    local labels="$2"
    local milestone="$3"
    local body="$4"
    echo "Creating issue: $title ($milestone)"
    gh issue create --title "$title" --label "$labels" --milestone "$milestone" --body "$body"
}

echo "==> Creating Issues..."

# M1 Foundation
create_issue "Bootstrap Spring Boot project with virtual threads" "feature,gateway,P0" "M1 Foundation" "- [ ] Configure Spring Boot 3.2+ with Java 21
- [ ] Set spring.threads.virtual.enabled=true
- [ ] Verify non-blocking I/O dispatch with virtual thread pool"

create_issue "Docker Compose for Postgres, Redis and gateway" "infra,devops,P0" "M1 Foundation" "- [ ] Configure pgvector/pgvector:pg16 container with health check
- [ ] Configure redis:7 container with health check
- [ ] Add gateway service definition and network bridging"

create_issue "Flyway migrations for the core schema" "feature,database,P0" "M1 Foundation" "- [ ] Create V1__init_schema.sql for tenants, api_keys, providers, request_logs
- [ ] Seed initial demo tenant and provider configuration
- [ ] Test migration execution on application startup"

create_issue "API key authentication filter and tenant context" "feature,security,auth,P0" "M1 Foundation" "- [ ] Extract Authorization Bearer header
- [ ] SHA-256 hash lookup with Caffeine cache (60s TTL / 10s negative)
- [ ] Set TenantContext in ThreadLocal and clear in finally block"

create_issue "Mock provider and chat completions skeleton" "feature,gateway,providers,P0" "M1 Foundation" "- [ ] Implement /v1/chat/completions endpoint
- [ ] Support configurable latency, error generation, and mock stream
- [ ] Match OpenAPI error and response contract"

create_issue "Write ADR 001: virtual threads over WebFlux" "docs,P1" "M1 Foundation" "- [ ] Document decision criteria: imperative debuggability, JDBC/JPA compatibility
- [ ] Archive in docs/adr/001-virtual-threads-vs-webflux.md"

# M2 Providers and streaming
create_issue "ProviderAdapter interface and request normalization" "feature,providers,P0" "M2 Providers and streaming" "- [ ] Define ProviderAdapter interface and ProviderException
- [ ] Standardize ChatCompletionRequest and ChatCompletionResponse models"

create_issue "OpenAI provider adapter" "feature,providers,P0" "M2 Providers and streaming" "- [ ] Implement client adapter calling OpenAI API
- [ ] Support WireMock stubs for automated unit/integration tests"

create_issue "Second provider adapter (Anthropic or Ollama)" "feature,providers,P0" "M2 Providers and streaming" "- [ ] Implement adapter for Ollama or Anthropic
- [ ] Support local offline development mode"

create_issue "SSE streaming with SseEmitter" "feature,gateway,P0" "M2 Providers and streaming" "- [ ] Implement SSE streaming for chat completions (stream=true)
- [ ] Maintain chunk framing compatible with OpenAI SSE spec"

create_issue "Cancel upstream calls on client disconnect" "feature,gateway,P0" "M2 Providers and streaming" "- [ ] Hook into client disconnect events on SseEmitter
- [ ] Abort upstream HTTP call immediately to prevent wasted tokens"

create_issue "Token usage extraction and request logging" "feature,observability,P1" "M2 Providers and streaming" "- [ ] Extract prompt_tokens and completion_tokens from provider responses
- [ ] Asynchronously record usage to request_logs table"

create_issue "Admin API for tenants and API keys" "feature,api,security,P0" "M2 Providers and streaming" "- [ ] Endpoint to create and manage tenants
- [ ] Endpoint to issue and revoke hashed API keys with raw key return once"

# M3 Routing and resilience
create_issue "Router with priority strategy and model aliases" "feature,routing,P0" "M3 Routing and resilience" "- [ ] Configure model aliases (e.g., default-fast -> [openai, ollama])
- [ ] Route requests according to provider health and priority"

create_issue "Timeouts, jittered retry and circuit breaker per provider" "feature,routing,P0" "M3 Routing and resilience" "- [ ] Resilience4j circuit breaker per provider
- [ ] Configurable connect/read timeouts and single jittered retry"

create_issue "Failover with failover count and streaming rule" "feature,routing,P0" "M3 Routing and resilience" "- [ ] Seamlessly fail over to secondary provider on 429/5xx/timeout
- [ ] Fail over only before first chunk for streaming responses
- [ ] Include X-Gateway-Failovers response header"

create_issue "Per-provider bulkhead for virtual threads" "feature,routing,P1" "M3 Routing and resilience" "- [ ] Enforce concurrent call limits per provider via Resilience4j bulkhead"

create_issue "Provider health checker and admin provider endpoints" "feature,routing,api,P1" "M3 Routing and resilience" "- [ ] Background health check polling
- [ ] Admin endpoints to view and toggle provider active status"

create_issue "Chaos tests with the mock provider" "test,routing,P0" "M3 Routing and resilience" "- [ ] Chaos test failure scenarios 1-5 and 13 using mock provider"

# M4 Rate limiting
create_issue "Redis Lua token bucket for RPM" "feature,ratelimit,P0" "M4 Rate limiting" "- [ ] Lua script for atomic token bucket check and decrement
- [ ] Test with Testcontainers Redis"

create_issue "TPM limiting with reserve and reconcile" "feature,ratelimit,P0" "M4 Rate limiting" "- [ ] Pre-flight token reservation based on estimated prompt length
- [ ] Post-flight reconciliation with actual token usage"

create_issue "429 responses and rate limit headers" "feature,ratelimit,api,P0" "M4 Rate limiting" "- [ ] Return 429 Too Many Requests on quota exceed
- [ ] Include Retry-After, X-RateLimit-Limit-RPM, X-RateLimit-Remaining-RPM headers"

create_issue "Monthly token budget enforcement" "feature,ratelimit,P1" "M4 Rate limiting" "- [ ] Track monthly tenant token consumption in Redis
- [ ] Flush to Postgres periodically and reject when budget depleted"

create_issue "Redis outage fallback and ADR 002" "feature,ratelimit,docs,P1" "M4 Rate limiting" "- [ ] Fallback policy during Redis outage (fail open with alert)
- [ ] Document in docs/adr/002-redis-lua-rate-limit.md"

create_issue "k6 multi-tenant fairness test" "test,ratelimit,P1" "M4 Rate limiting" "- [ ] Script 3 tenants in k6, with one tenant flooding at 10x limit
- [ ] Verify well-behaved tenants experience zero errors"

# M5 Semantic cache
create_issue "Embedding client and semantic_cache table" "feature,cache,database,P0" "M5 Semantic cache" "- [ ] Embedding client with 200ms timeout fallback to cache miss
- [ ] Table semantic_cache with pgvector HNSW index"

create_issue "Exact match and semantic lookup with tenant isolation" "feature,cache,security,P0" "M5 Semantic cache" "- [ ] Fast exact match lookup on prompt hash
- [ ] Cosine similarity search scoped to tenant_id and model"

create_issue "Cache eligibility rules and bypass header" "feature,cache,P0" "M5 Semantic cache" "- [ ] Cache only low temperature (<= 0.2), non-tool responses
- [ ] Support Cache-Control: no-cache bypass header"

create_issue "Async cache write, TTL and purge endpoint" "feature,cache,P1" "M5 Semantic cache" "- [ ] Asynchronous write to cache after response completion
- [ ] Configurable TTL and admin purge endpoint"

create_issue "Cache headers and metrics" "feature,cache,observability,P1" "M5 Semantic cache" "- [ ] Emit X-Cache: HIT or MISS headers
- [ ] Record cache hit ratio and latency saved metrics"

create_issue "Cache evaluation set, precision report and ADR 003" "test,cache,docs,P0" "M5 Semantic cache" "- [ ] Evaluation benchmark on 100+ prompt pairs
- [ ] Set similarity threshold based on empirical data and record in ADR 003"

# M6 Observability
create_issue "Micrometer metrics with bounded labels" "feature,observability,P0" "M6 Observability" "- [ ] Request counts, latencies (p50/p95/p99), token usage, breaker states
- [ ] Strict tag cardinality bounds"

create_issue "Prometheus and Grafana dashboards as code" "infra,observability,P0" "M6 Observability" "- [ ] Prometheus scrape configs
- [ ] 4 provisioned Grafana dashboard JSON files"

create_issue "OpenTelemetry tracing" "feature,observability,P1" "M6 Observability" "- [ ] Propagate trace and span IDs across client, gateway, and upstream calls"

create_issue "Structured JSON logs with request and trace ids" "feature,observability,P1" "M6 Observability" "- [ ] Logback JSON encoder with MDC tenant, request, and trace correlation IDs"

create_issue "Alert rules for the failure scenarios" "infra,observability,P2" "M6 Observability" "- [ ] Prometheus alert rules for provider outages, error spikes, and cache degradation"

# M7 Incident analyzer
create_issue "Digest job for request logs" "feature,analyzer,P0" "M7 Incident analyzer" "- [ ] Scheduled job summarizing recent request logs into incident digests"

create_issue "Ingest runbooks into incident_docs" "feature,analyzer,docs,P1" "M7 Incident analyzer" "- [ ] Vectorize and ingest runbooks into incident_docs table"

create_issue "Analyzer endpoint with RAG and citations" "feature,analyzer,P0" "M7 Incident analyzer" "- [ ] Endpoint /admin/incidents/analyze
- [ ] Retrieve logs + metrics + runbooks and generate explanation with citations"

create_issue "Redact secrets and PII before embedding" "security,analyzer,P0" "M7 Incident analyzer" "- [ ] Sanitization filter removing API keys, tokens, and PII prior to embedding"

create_issue "Incident simulator scripts" "test,analyzer,P0" "M7 Incident analyzer" "- [ ] Automated scripts simulating provider outage, rate limit storm, and latency spikes"

create_issue "Analyzer evaluation on simulated incidents" "test,analyzer,P1" "M7 Incident analyzer" "- [ ] Verify incident analyzer correctly identifies root cause on simulated outages"

# M8 Hardening and release
create_issue "Security hardening pass" "security,P0" "M8 Hardening and release" "- [ ] Dependency and container scanning, non-root user in Dockerfile
- [ ] Constant-time key comparison and input validation"

create_issue "Testcontainers integration test suite" "test,P0" "M8 Hardening and release" "- [ ] Complete end-to-end suite with Postgres, Redis, and WireMock containers"

create_issue "OpenAPI contract tests and Swagger UI" "test,api,P1" "M8 Hardening and release" "- [ ] Validate gateway responses against docs/openapi.yaml contract"

create_issue "k6 load tests and benchmarks.md" "test,docs,P0" "M8 Hardening and release" "- [ ] Execute load tests measuring throughput and p95/p99 gateway overhead
- [ ] Publish results in docs/benchmarks.md"

create_issue "Helm chart or Kubernetes manifests" "infra,devops,P1" "M8 Hardening and release" "- [ ] Basic Kubernetes manifests with liveness/readiness probes and resource limits"

create_issue "Deploy live demo" "infra,devops,P1" "M8 Hardening and release" "- [ ] One-command local startup and cloud deployment instructions"

create_issue "README, architecture docs and demo video" "docs,P0" "M8 Hardening and release" "- [ ] Finalize README with quickstart, architecture diagrams, and recorded demo"

# M9 Stretch
create_issue "Kafka request events and anomaly consumer" "feature,stretch,P2" "M9 Stretch" "- [ ] Stream request events to Kafka topic for anomaly detection"

create_issue "Auto-trigger analyzer from anomalies" "feature,analyzer,stretch,P2" "M9 Stretch" "- [ ] Automatically dispatch Incident Analyzer when anomaly threshold breached"

create_issue "React admin dashboard" "feature,stretch,P2" "M9 Stretch" "- [ ] Lightweight frontend dashboard for tenant, key, and metrics management"

create_issue "Cost-aware routing" "feature,routing,stretch,P2" "M9 Stretch" "- [ ] Dynamic routing optimizing for token cost and latency targets"

echo "==> Done! Created 53 issues across 9 milestones."
