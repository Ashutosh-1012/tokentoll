# Architecture: Multi-Tenant LLM Gateway

All diagrams use [Mermaid](https://mermaid.js.org/). They render automatically on GitHub, and you can edit them for free at [mermaid.live](https://mermaid.live) or in VS Code with a Mermaid preview extension.

Colors: gray = external, purple = our service, teal = data store or infrastructure.

---

## 1. System context

```mermaid
flowchart LR
    clients["Client apps<br/>Tenant API keys"]
    ops["Operators<br/>Admin API"]
    gw["LLM gateway<br/>Multi-tenant proxy"]
    providers["LLM providers<br/>OpenAI, Anthropic"]
    pg[("PostgreSQL<br/>pgvector, logs")]
    redis[("Redis<br/>Rate-limit state")]
    obs["Observability<br/>Metrics, traces"]

    clients --> gw
    ops --> gw
    gw --> providers
    gw --> pg
    gw --> redis
    gw --> obs

    classDef ext fill:#F1EFE8,stroke:#5F5E5A,color:#2C2C2A
    classDef svc fill:#EEEDFE,stroke:#534AB7,color:#26215C
    classDef store fill:#E1F5EE,stroke:#0F6E56,color:#04342C
    class clients,ops,providers ext
    class gw svc
    class pg,redis,obs store
```

---

## 2. High-level design: request path

```mermaid
flowchart TB
    client["Client apps"]

    subgraph gateway["Gateway service"]
        auth["Auth and tenant filter"]
        rl["Rate limiter<br/>Redis Lua buckets"]
        cache["Semantic cache<br/>Vector similarity"]
        router["Router<br/>Failover, breakers"]
        auth --> rl --> cache --> router
    end

    redis[("Redis<br/>Rate-limit state")]
    pg[("PostgreSQL<br/>Cache, pgvector")]
    llm["LLM providers<br/>OpenAI, Anthropic"]

    client --> auth
    rl <--> redis
    cache <--> pg
    router --> llm

    classDef ext fill:#F1EFE8,stroke:#5F5E5A,color:#2C2C2A
    classDef svc fill:#EEEDFE,stroke:#534AB7,color:#26215C
    classDef store fill:#E1F5EE,stroke:#0F6E56,color:#04342C
    class client,llm ext
    class auth,rl,cache,router svc
    class redis,pg store
```

---

## 3. High-level design: telemetry and incident analyzer

```mermaid
flowchart LR
    gw["Gateway service<br/>Every request"]
    mic["Micrometer<br/>Metrics and spans"]
    prom[("Prometheus<br/>Scrape, alerts")]
    logs[("Usage logs<br/>PostgreSQL")]
    digest["Digest job<br/>Summarize, embed"]
    docs[("incident_docs<br/>pgvector")]
    analyzer["Incident analyzer<br/>RAG plus LLM"]
    operator["Operator<br/>Asks, reads answer"]

    gw --> mic --> prom
    gw --> logs
    logs --> digest
    digest --> docs
    docs --> analyzer
    prom --> analyzer
    operator <--> analyzer

    classDef ext fill:#F1EFE8,stroke:#5F5E5A,color:#2C2C2A
    classDef svc fill:#EEEDFE,stroke:#534AB7,color:#26215C
    classDef store fill:#E1F5EE,stroke:#0F6E56,color:#04342C
    class operator ext
    class gw,mic,digest,analyzer svc
    class prom,logs,docs store
```

The analyzer never reads raw logs. A scheduled job condenses them into small digests, so the model receives bounded, grounded context.

---

## 4. Database ER diagram

```mermaid
erDiagram
    tenants ||--o{ api_keys : has
    tenants ||--o{ request_logs : generates
    tenants ||--o{ semantic_cache : owns
    providers ||--o{ request_logs : serves

    tenants {
        uuid id PK
        string name
        string plan
        int rpm_limit
        int tpm_limit
        bigint monthly_token_budget
        timestamp created_at
    }
    api_keys {
        uuid id PK
        uuid tenant_id FK
        string key_hash
        string label
        boolean active
        timestamp created_at
    }
    providers {
        uuid id PK
        string name
        int priority
        boolean enabled
        numeric cost_per_1k_input
        numeric cost_per_1k_output
    }
    request_logs {
        uuid id PK
        uuid tenant_id FK
        string provider
        string model
        int status
        boolean cache_hit
        int failover_count
        int input_tokens
        int output_tokens
        int latency_ms
        string error_type
        timestamp created_at
    }
    semantic_cache {
        uuid id PK
        uuid tenant_id FK
        string model
        string prompt_hash
        vector prompt_embedding
        jsonb response
        int hit_count
        timestamp expires_at
    }
    incident_docs {
        uuid id PK
        string source
        string content
        vector embedding
        timestamp created_at
    }
```

Notes:
- Only `api_keys.tenant_id` is a hard foreign key in the SQL schema. The links from `request_logs` and `semantic_cache` are logical, which keeps hot-path log writes cheap. Consider adding a real foreign key on `semantic_cache`.
- `incident_docs` is deliberately standalone: it holds shared runbooks and log digests.

---

## 5. Main request flow (rate limit, cache hit, miss, failover)

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant G as Gateway
    participant R as Redis
    participant P as Postgres
    participant A as Provider A
    participant B as Provider B

    C->>G: Request + API key
    G->>R: Check limits
    alt Over limit
        R-->>G: Rejected
        G-->>C: 429 + Retry-After
    else Within limit
        G->>P: Semantic cache lookup
        alt Cache hit
            P-->>G: Cached response
            G-->>C: Response (X-Cache HIT)
        else Cache miss
            G->>A: Call provider
            A--xG: Timeout or 5xx
            G->>B: Failover call
            B-->>G: Response
            G-)P: Async cache write + usage log
            G-->>C: Response (X-Cache MISS)
        end
    end
```

---

## 6. Request flows

| Flow | Summary |
|---|---|
| Chat completion, cache miss | Authenticate, check Redis limits, cache lookup misses, router calls the best healthy provider, return the response, then write the cache and usage log asynchronously. |
| Cache hit | Same first steps, but the lookup matches above the similarity threshold for that tenant and model. Return immediately with `X-Cache: HIT`. No provider call. |
| Provider failover | A timeout or 5xx counts toward the circuit breaker. The router retries on the next provider within the time budget and records `failover_count`. For streaming, failover is only safe before the first token is sent. |
| Rate limited | The Redis Lua script rejects the request before the cache or providers are touched. Return `429` with `Retry-After` and `X-RateLimit-*` headers. Token limits reserve an estimate up front and reconcile after the response. |
| Streaming completion | Same checks, then forward chunks through an `SseEmitter`. On client disconnect, close the upstream connection immediately. Cache write and token accounting happen after the stream completes. |
| Incident analysis | An operator asks about a time window. The analyzer pulls aggregates from Prometheus and the closest digests from `incident_docs`, asks the LLM for a summary, probable cause and actions with citations, and returns the result read-only. |
