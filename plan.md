# plan.md: Build the Multi-Tenant LLM Gateway end to end

This is the master execution plan. It tells you what to do, in what order, and when you are done. The detailed designs live in the companion files; this file links them together.

| File | Use it for |
|---|---|
| `llm-gateway-project-plan.md` | Scope, stack, week-by-week goals, interview prep |
| `architecture.md` | Context, HLD, ER and request-flow diagrams (Mermaid) |
| `component-design.md` | Per-component design, Lua script, sequence diagrams |
| `openapi.yaml` | API contract (source of truth for endpoints and errors) |
| `security-and-failure-scenarios.md` | Threats, 24 failure scenarios, chaos tests, alerts |
| `github-roadmap.md` + `create-github-issues.sh` | 9 milestones and 53 issues with acceptance criteria |
| `001-virtual-threads-vs-webflux.md` | ADR 001 |

**Stack:** Java 21, Spring Boot 3.2+ (MVC, virtual threads), PostgreSQL 16 + pgvector, Redis, Resilience4j, Micrometer, Prometheus, Grafana, Docker Compose, GitHub Actions.
**Pace:** about 12 hours per week. **Start:** Monday 16 Nov 2026. **Core finish:** Sunday 24 Jan 2027 (10 weeks).

---

## Phase 0: Setup (do this weekend, about 2 hours)

1. Install: JDK 21, Maven or Gradle, Docker, `gh` (GitHub CLI), k6, an IDE.
2. Create the repo and folders:
   ```bash
   gh repo create llm-gateway --public --clone && cd llm-gateway
   mkdir -p docs/adr docs/runbooks deploy loadtest .github/workflows
   ```
3. Copy the planning files in:
   - `architecture.md`, `component-design.md`, `security-and-failure-scenarios.md`, `github-roadmap.md` go in `docs/`
   - `001-virtual-threads-vs-webflux.md` goes in `docs/adr/`
   - `openapi.yaml` goes in `docs/` (move it to `gateway/src/main/resources` later if you serve it)
   - `create-github-issues.sh` goes in the repo root
4. Create the backlog on GitHub (run **once**):
   ```bash
   chmod +x create-github-issues.sh && ./create-github-issues.sh
   ```
5. In GitHub, create a Project board and add all issues. Columns: Backlog, This week, In progress, Review, Done.
6. Get API keys: one real provider (OpenAI or Anthropic). Use Ollama locally as the free second provider. Never commit keys; use a `.env` file listed in `.gitignore`.
7. Commit: `chore: add planning docs`.

**Exit:** repo exists, 53 issues and 9 milestones visible, nothing coded yet.

---

## Working loop (repeat for every issue)

1. Move the issue to In progress and create a branch: `git checkout -b 12-api-key-auth`.
2. Re-read the matching section in `component-design.md` and the issue's acceptance criteria.
3. Write the failing test first where practical, then the code.
4. Run the full test suite locally, then push and open a pull request that says `Closes #12`.
5. CI must be green. Tick every acceptance checkbox, merge, delete the branch.
6. Update the README or docs in the same pull request if behavior changed.

**Weekly ritual (Sunday, 30 minutes):** demo the week's result to yourself, note actual hours versus estimate, move unfinished P1 issues forward, and pick next week's issues.

---

## Phase 1: Foundation (M1, due 22 Nov, about 12 h)

**Goal:** a running skeleton with auth and a mock provider.

| Order | Task | Notes |
|---|---|---|
| 1 | Generate Spring Boot project | Spring Initializr: Web, Validation, Actuator, Data JPA, Flyway, PostgreSQL Driver, Data Redis, Testcontainers. Set `spring.threads.virtual.enabled=true` |
| 2 | Docker Compose | Services: `pgvector/pgvector:pg16`, `redis:7`, gateway. Health checks on all |
| 3 | Flyway migrations | Tables from the ER diagram: tenants, api_keys, providers, request_logs. Add a seed migration for a demo tenant |
| 4 | Auth filter | SHA-256 hash, Caffeine cache (60 s / 10 s negative), tenant context cleared in `finally` |
| 5 | Mock provider + `/v1/chat/completions` | Configurable latency, errors, streaming. Standard error shape from `openapi.yaml` |
| 6 | CI | GitHub Actions: build and test on every pull request |
| 7 | Copy ADR 001 into the repo | Already written |

**Demo:** `docker compose up`, then `curl` with the demo key returns a mock completion; a bad key returns 401.

---

## Phase 2: Providers and streaming (M2, due 6 Dec, about 19 h)

**Goal:** real providers, streaming, admin basics.

1. Define `ProviderAdapter` and `ProviderException` (see `component-design.md`, section 5).
2. Build the OpenAI adapter, then Ollama (or Anthropic). Record real responses as WireMock stubs for tests.
3. Streaming with `SseEmitter`; close the upstream call on client disconnect (test it 1000 times).
4. Extract token usage; write `request_logs` asynchronously.
5. Admin API for tenants and keys, with a separate admin token. Key returned once, stored hashed.

**Demo:** same request works on both real providers; streaming works from `curl -N`; create a tenant and key through the admin API.

---

## Phase 3: Routing and resilience (M3, due 13 Dec, about 14 h)

**Goal:** survive provider failure.

1. Router with model aliases (`default-small` maps to an ordered provider list in config).
2. Resilience4j per provider: timeout, one jittered retry, circuit breaker; bulkhead for concurrency.
3. Failover with `failover_count` and the `X-Gateway-Failovers` header; streaming fails over only before the first chunk.
4. Health checker plus provider admin endpoints.
5. Chaos tests using the mock provider (failure scenarios 1 to 5 and 13).

**Demo:** stop the primary provider; requests still succeed from the backup and the breaker state is visible.

---

## Phase 4: Rate limiting (M4, due 20 Dec, about 14 h)

**Goal:** fair per-tenant limits.

1. Lua token bucket for requests per minute; test with Testcontainers Redis.
2. Tokens per minute with reserve and reconcile.
3. 429 responses with `Retry-After` and `X-RateLimit-*` headers.
4. Monthly budget (Redis counter flushed to Postgres).
5. Redis outage fallback and ADR 002 (`docs/adr/002-redis-lua-rate-limit.md`).
6. k6 fairness test: three tenants, one at 10x its limit.

**Demo:** the noisy tenant gets 429s while the other two see stable latency and no errors.

---

## Phase 5: Semantic cache (M5, due 27 Dec, about 14 h)

**Goal:** a cache you can prove is safe.

1. Embedding client (with timeout falling back to a cache miss) and the `semantic_cache` table with an HNSW index.
2. Exact-match lookup, then similarity lookup, always filtered by tenant and model.
3. Eligibility rules (low temperature, no tools, `finish_reason` stop) and the `Cache-Control: no-cache` bypass.
4. Async write, TTL, purge endpoint, `X-Cache` headers.
5. Evaluation set of at least 100 prompt pairs including look-alikes that must not match. Choose the threshold from data and record it in ADR 003.

**Demo:** a table showing hit rate, latency saved and false-positive rate at each threshold.

---

## Phase 6: Observability (M6, due 3 Jan, about 10 h)

**Goal:** see everything.

1. Micrometer metrics with bounded label cardinality (table in `component-design.md`, section 7).
2. Prometheus and Grafana in Docker Compose; four dashboards committed as JSON.
3. OpenTelemetry tracing and structured JSON logs with request and trace ids.
4. Alert rules for the main failure scenarios.

**Demo:** one provider outage visible in metrics, a trace and logs at the same time.

---

## Phase 7: Incident analyzer (M7, due 17 Jan, about 15 h)

**Goal:** your differentiator.

1. Digest job: summarize `request_logs` into short digests, redact, embed, store in `incident_docs`.
2. Write at least four runbooks (provider outage, rate-limit storm, cache problem, latency spike) in `docs/runbooks/` and ingest them.
3. Analyzer endpoint: Prometheus aggregates plus nearest digests and runbooks, then the LLM, then JSON and citation validation, with one retry. Read-only, using a dedicated internal tenant.
4. Incident simulator scripts for four scenarios.
5. Evaluate: does the analysis name the correct cause for each scenario? Record results in `docs/benchmarks.md`.

**Demo:** trigger an outage with a script, call the analyzer, and get a correct explanation with citations.

---

## Phase 8: Hardening and release (M8, due 24 Jan, about 21 h)

**Goal:** something a stranger can run and an interviewer can trust.

1. Security pass: every box in section A3 of `security-and-failure-scenarios.md`; dependency, container and secret scans in CI; non-root container.
2. Testcontainers end-to-end suite and OpenAPI contract tests (Swagger UI in non-production profiles).
3. k6 load tests; publish honest numbers in `docs/benchmarks.md`.
4. Kubernetes manifests or a Helm chart with probes, resource limits and graceful shutdown.
5. Live demo or a one-command local setup.
6. README, final diagrams and a 3-minute demo video or GIF.

**Demo:** clone, `docker compose up`, run the incident simulator, and watch Grafana plus the analyzer answer.

---

## Phase 9: Stretch (only after Phase 8 is shipped, due 14 Feb)

Kafka anomaly detection, auto-triggering the analyzer from anomalies, a React dashboard, cost-aware routing. Skip all of it if you are already interviewing.

---

## Timeline at a glance

| Week | Dates | Milestone |
|---|---|---|
| 0 | 14 to 15 Nov | Phase 0 setup |
| 1 | 16 to 22 Nov | M1 Foundation |
| 2 to 3 | 23 Nov to 6 Dec | M2 Providers and streaming |
| 4 | 7 to 13 Dec | M3 Routing and resilience |
| 5 | 14 to 20 Dec | M4 Rate limiting |
| 6 | 21 to 27 Dec | M5 Semantic cache |
| 7 | 28 Dec to 3 Jan | M6 Observability |
| 8 to 9 | 4 to 17 Jan | M7 Incident analyzer |
| 10 | 18 to 24 Jan | M8 Hardening and release |

If you fall behind, cut in this order: stretch, P2 issues, OpenTelemetry tracing, Helm chart, live demo. Never cut tests, benchmarks or the README.

---

## Job search in parallel

| When | Action |
|---|---|
| Week 1 | Update resume and LinkedIn headline; start a short build log |
| After M3 | Write a post on failover design; start light applications |
| After M5 | Post your cache accuracy numbers; run mock system-design interviews using this project |
| After M8 | Publish the repo and demo; apply actively and ask for referrals |
| Throughout | Keep practising DSA and general system design; this project supports them but does not replace them |

Resume bullets and the 10 interview questions are in `llm-gateway-project-plan.md`, sections 13 and 14. Fill in your real numbers from `docs/benchmarks.md`.

---

## Definition of done (project level)

- [ ] `docker compose up` starts gateway, Postgres, Redis, Prometheus and Grafana
- [ ] Two real providers plus the mock work, with failover demonstrable
- [ ] Rate limiting, semantic cache and incident analyzer each demonstrable in under 5 minutes
- [ ] Tests and CI green; benchmarks published with the test setup described
- [ ] All P0 issues closed; every acceptance checkbox ticked
- [ ] README, `docs/architecture.md`, `openapi.yaml`, 3 ADRs, 4 runbooks, demo video
- [ ] You can answer the 10 interview questions without notes

---

## Risks to watch

| Risk | What to do |
|---|---|
| Scope creep | Finish each milestone's demo before opening the next |
| Real API cost | Develop against the mock and Ollama; set a spending cap on real providers |
| Streaming failover is hard | Ship non-streaming failover first, then add streaming |
| Estimates slip | Track actual hours weekly; move P1 issues rather than extending dates silently |
| Motivation dips | Every week ends in something demoable; if stuck for over 2 hours, write down the question and move to another issue |
