# ADR 001: Why virtual threads over WebFlux

- **Status:** Accepted
- **Date:** 2026-11-13
- **Deciders:** Project author

## Context

The gateway is an I/O-bound proxy. Almost all of its time is spent waiting on network calls: provider APIs, Redis, and PostgreSQL. LLM responses can take seconds, and some are streamed, so many requests are in flight at once and each one holds a connection for a long time.

Two approaches could handle this concurrency on the JVM:

1. **Spring WebFlux (reactive):** non-blocking I/O with `Mono`/`Flux`, a small number of event-loop threads, and built-in backpressure.
2. **Spring MVC with virtual threads (Java 21+):** ordinary blocking code, where each request runs on a cheap virtual thread and blocking calls no longer tie up an OS thread. Enabled with `spring.threads.virtual.enabled=true`.

## Decision

Use **Spring MVC with virtual threads**. Streaming is done with `SseEmitter` (or `StreamingResponseBody`), and provider calls use `RestClient`.

## Options considered

### Option A: WebFlux (reactive)

**Gains**
- Backpressure and cancellation are built into the model, which suits streaming well.
- Very low thread and memory use at extreme concurrency.
- Natural fit for fan-out calls (for example, hedged requests to several providers).

**Costs**
- Steep learning curve. Code is written as operator chains, and stack traces are harder to read.
- Request context such as tenant ID must flow through the Reactor context instead of a simple `ThreadLocal`.
- Any accidental blocking call (JDBC, a blocking SDK) can stall the event loop.
- Some tooling is less mature or more awkward (JPA, parts of the test setup).

### Option B: Spring MVC + virtual threads (chosen)

**Gains**
- Simple, readable, sequential code that is easy to debug and test.
- Scales well for I/O-bound work like this, with no need to rewrite the stack.
- Works with the usual tools: JPA, Resilience4j, Lettuce, Testcontainers, `ThreadLocal`-based context.
- Faster to build and easier to explain, which matters for a time-boxed project.

**Costs**
- No built-in backpressure. Concurrency must be limited explicitly, for example with a per-provider bulkhead (semaphore), since virtual threads make it cheap to start thousands of concurrent upstream calls.
- On Java 21, `synchronized` blocks around blocking calls can pin the carrier thread. Use `ReentrantLock` instead.
- Streaming cancellation needs care: when the client disconnects, the upstream connection must be closed explicitly through the emitter callbacks, so tokens are not paid for after nobody is listening.
- Slightly higher resource use than a tuned reactive stack at very high concurrency.

## Consequences

- Application code stays blocking and sequential.
- Every provider has a concurrency cap (bulkhead), and rate limits protect upstreams from overload.
- Tenant context lives in a request-scoped holder and is always cleared in a `finally` block.
- Streaming failover is only attempted before the first token is sent; this rule is independent of the threading model.
- Load tests will measure gateway overhead and behavior under concurrency, so the decision is backed by data and can be revisited.

## When I would switch to WebFlux

Revisit this decision if any of these become true:

- **Scale:** load tests or production data show that memory or carrier-thread limits, not upstream providers, are the bottleneck at the concurrency we need.
- **Streaming fan-out:** the gateway needs to stream to or merge from many providers at once for a single request (hedging, speculative execution, ensembles), where reactive composition and backpressure clearly simplify the code.
- **Backpressure becomes a requirement:** slow consumers need to push back on upstream producers at scale, and manual limits are no longer enough.
- **Team and stack:** the team is already fluent in reactive programming and the surrounding stack (database drivers, SDKs) is non-blocking end to end.

If we switch, the provider adapter interface (`chat()`, `chatStream()`, `health()`) is the boundary to change, so the rest of the system should be largely unaffected.
