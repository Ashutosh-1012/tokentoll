# Implementation Roadmap: Milestones and GitHub Issues

This file is the readable version of the backlog. The script `create-github-issues.sh` creates the same milestones, labels and issues (with acceptance criteria) in your repository.

## How to create everything on GitHub

1. Create the repository and clone it.
2. Install the GitHub CLI and sign in: `gh auth login`.
3. From inside the repo, run:

```bash
chmod +x create-github-issues.sh
./create-github-issues.sh
```

Run it once only. Running it again creates duplicate issues. Edit the due dates in the script first if your start date differs.

Optional: create a GitHub Project (board) and add all issues with `gh project item-add`, or use the web UI's "Add items" button.

---

## Planning assumptions

- Start date: Monday 16 November 2026. Pace: about 12 hours per week.
- Size legend: S is about 1 hour, M about 2 to 3 hours, L about 4 hours.
- The backlog totals roughly 120 hours, which is about 10 weeks at this pace. This is more than the 8-week estimate in the first plan, because the admin API, contract tests and failure testing are now counted. To hit 8 weeks, either work about 15 hours per week or cut P1 and P2 items first.
- Cut order if you fall behind: stretch (M9), then P2, then OpenTelemetry tracing, Helm chart, live demo, in that order. Never cut the README, tests or benchmarks.

## Labels

| Group | Labels |
|---|---|
| Type | `feature`, `test`, `docs`, `infra`, `security`, `stretch` |
| Area | `gateway`, `auth`, `database`, `providers`, `routing`, `ratelimit`, `cache`, `observability`, `analyzer`, `devops`, `api` |
| Priority | `P0` must have, `P1` should have, `P2` nice to have |

---

## Milestones overview

| Milestone | Due | Goal | Exit criteria (demo) | Est. |
|---|---|---|---|---|
| M1 Foundation | 22 Nov 2026 | Running skeleton with auth and mock provider | `docker compose up`, then curl with a valid key returns a mock completion. Invalid key returns 401. CI green | ~12 h |
| M2 Providers and streaming | 6 Dec 2026 | Real providers, streaming, admin basics | Same request works on two real providers. Streaming works. Tenants and keys managed via admin API | ~19 h |
| M3 Routing and resilience | 13 Dec 2026 | Failover and circuit breakers | Killing the primary provider still returns success from the backup. Breaker state visible | ~14 h |
| M4 Rate limiting | 20 Dec 2026 | Fair per-tenant limits | k6 shows tenants limited independently. 429 with correct headers | ~14 h |
| M5 Semantic cache | 27 Dec 2026 | Measured cache | Hit rate, latency saved and false-positive rate documented | ~14 h |
| M6 Observability | 3 Jan 2027 | See everything | One provider outage visible across metrics, traces and logs, with alerts | ~10 h |
| M7 Incident analyzer | 17 Jan 2027 | Differentiator feature | Simulated outage explained correctly, with citations | ~15 h |
| M8 Hardening and release | 24 Jan 2027 | Shippable project | Security pass, tests, benchmarks, deployed demo, README and video | ~21 h |
| M9 Stretch | 14 Feb 2027 | Optional extras | Kafka anomaly detection, React dashboard, cost-aware routing | open |

---

## M1 Foundation

| Issue | Labels | Size |
|---|---|---|
| Bootstrap Spring Boot project with virtual threads | feature, gateway, P0 | M |
| Docker Compose for Postgres, Redis and gateway | infra, devops, P0 | S |
| Flyway migrations for the core schema | feature, database, P0 | M |
| API key authentication filter and tenant context | feature, security, auth, P0 | M |
| Mock provider and chat completions skeleton | feature, gateway, providers, P0 | M |
| Write ADR 001: virtual threads over WebFlux | docs, P1 | S |

## M2 Providers and streaming

| Issue | Labels | Size |
|---|---|---|
| ProviderAdapter interface and request normalization | feature, providers, P0 | M |
| OpenAI provider adapter | feature, providers, P0 | M |
| Second provider adapter (Anthropic or Ollama) | feature, providers, P0 | M |
| SSE streaming with SseEmitter | feature, gateway, P0 | L |
| Cancel upstream calls on client disconnect | feature, gateway, P0 | M |
| Token usage extraction and request logging | feature, observability, P1 | M |
| Admin API for tenants and API keys | feature, api, security, P0 | M |

## M3 Routing and resilience

| Issue | Labels | Size |
|---|---|---|
| Router with priority strategy and model aliases | feature, routing, P0 | M |
| Timeouts, jittered retry and circuit breaker per provider | feature, routing, P0 | M |
| Failover with failover count and streaming rule | feature, routing, P0 | M |
| Per-provider bulkhead for virtual threads | feature, routing, P1 | S |
| Provider health checker and admin provider endpoints | feature, routing, api, P1 | M |
| Chaos tests with the mock provider | test, routing, P0 | M |

## M4 Rate limiting

| Issue | Labels | Size |
|---|---|---|
| Redis Lua token bucket for RPM | feature, ratelimit, P0 | M |
| TPM limiting with reserve and reconcile | feature, ratelimit, P0 | L |
| 429 responses and rate limit headers | feature, ratelimit, api, P0 | S |
| Monthly token budget enforcement | feature, ratelimit, P1 | M |
| Redis outage fallback and ADR 002 | feature, ratelimit, docs, P1 | S |
| k6 multi-tenant fairness test | test, ratelimit, P1 | M |

## M5 Semantic cache

| Issue | Labels | Size |
|---|---|---|
| Embedding client and semantic_cache table | feature, cache, database, P0 | M |
| Exact match and semantic lookup with tenant isolation | feature, cache, security, P0 | M |
| Cache eligibility rules and bypass header | feature, cache, P0 | S |
| Async cache write, TTL and purge endpoint | feature, cache, P1 | M |
| Cache headers and metrics | feature, cache, observability, P1 | S |
| Cache evaluation set, precision report and ADR 003 | test, cache, docs, P0 | L |

## M6 Observability

| Issue | Labels | Size |
|---|---|---|
| Micrometer metrics with bounded labels | feature, observability, P0 | M |
| Prometheus and Grafana dashboards as code | infra, observability, P0 | M |
| OpenTelemetry tracing | feature, observability, P1 | M |
| Structured JSON logs with request and trace ids | feature, observability, P1 | S |
| Alert rules for the failure scenarios | infra, observability, P2 | S |

## M7 Incident analyzer

| Issue | Labels | Size |
|---|---|---|
| Digest job for request logs | feature, analyzer, P0 | M |
| Ingest runbooks into incident_docs | feature, analyzer, docs, P1 | S |
| Analyzer endpoint with RAG and citations | feature, analyzer, P0 | L |
| Redact secrets and PII before embedding | security, analyzer, P0 | M |
| Incident simulator scripts | test, analyzer, P0 | M |
| Analyzer evaluation on simulated incidents | test, analyzer, P1 | M |

## M8 Hardening and release

| Issue | Labels | Size |
|---|---|---|
| Security hardening pass | security, P0 | M |
| Testcontainers integration test suite | test, P0 | L |
| OpenAPI contract tests and Swagger UI | test, api, P1 | M |
| k6 load tests and benchmarks.md | test, docs, P0 | M |
| Helm chart or Kubernetes manifests | infra, devops, P1 | M |
| Deploy live demo | infra, devops, P1 | M |
| README, architecture docs and demo video | docs, P0 | L |

## M9 Stretch

| Issue | Labels | Size |
|---|---|---|
| Kafka request events and anomaly consumer | feature, stretch, P2 | L |
| Auto-trigger analyzer from anomalies | feature, analyzer, stretch, P2 | M |
| React admin dashboard | feature, stretch, P2 | L |
| Cost-aware routing | feature, routing, stretch, P2 | M |

---

## Working agreement

- One issue per branch and pull request, titled with the issue number.
- Every issue closes only when its acceptance criteria are checked and tests pass.
- Each milestone ends with a short demo and a changelog note. If a milestone slips, move the unfinished P1 issues to the next one rather than extending the date silently.
- Keep the README and `docs/` updated as part of each milestone, not at the end.
