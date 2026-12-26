package com.gateway.llm_gateway.logging;

import com.gateway.llm_gateway.anomaly.UsageEvent;
import com.gateway.llm_gateway.anomaly.UsageEventPublisher;
import com.gateway.llm_gateway.entity.RequestLog;
import com.gateway.llm_gateway.repository.RequestLogRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

/**
 * Asynchronously records request audit logs to PostgreSQL.
 *
 * WHY ASYNC?
 * The client response is already sent before this method runs.
 * Without @Async: client waits (response time) + (DB insert time) = slow.
 * With @Async:    client gets response immediately. DB write happens in background.
 *
 * HOW @Async WORKS:
 * When you annotate a method with @Async, Spring wraps the method call in a
 * Runnable and submits it to the thread pool configured in application.properties:
 *   spring.task.execution.pool.core-size=4
 *   spring.task.execution.pool.max-size=16
 *
 * The calling thread (the virtual thread handling the HTTP request) returns
 * immediately after submitting the task. The DB write happens on a pool thread.
 *
 * IMPORTANT: @Async only works when called from OUTSIDE the same class.
 * (Spring uses a proxy. If you call saveLog() from within AsyncUsageLogger,
 * the proxy is bypassed and it runs synchronously.)
 *
 * DATA LOGGED:
 * - Which tenant made the request
 * - Which provider served it (or failover chain)
 * - How many tokens were consumed (for cost tracking)
 * - Latency in milliseconds
 * - HTTP status code
 * - Whether it was a cache hit (Phase 5)
 * - Number of provider failovers
 */
@Service
@Slf4j
public class AsyncUsageLogger {

    private final RequestLogRepository requestLogRepository;
    private final UsageEventPublisher usageEventPublisher;

    public AsyncUsageLogger(RequestLogRepository requestLogRepository) {
        this(requestLogRepository, (UsageEventPublisher) null);
    }

    @Autowired
    public AsyncUsageLogger(RequestLogRepository requestLogRepository,
                            ObjectProvider<UsageEventPublisher> usageEventPublisherProvider) {
        this(requestLogRepository, usageEventPublisherProvider.getIfAvailable());
    }

    public AsyncUsageLogger(RequestLogRepository requestLogRepository,
                            UsageEventPublisher usageEventPublisher) {
        this.requestLogRepository = requestLogRepository;
        this.usageEventPublisher = usageEventPublisher;
    }

    @Async
    public void log(LogEntry entry) {
        try {
            RequestLog requestLog = RequestLog.builder()
                    .tenantId(entry.tenantId())
                    .provider(entry.providerId())
                    .model(entry.model())
                    .status(entry.statusCode())
                    .cacheHit(entry.cacheHit())
                    .failoverCount(entry.failoverCount())
                    .inputTokens(entry.promptTokens())
                    .outputTokens(entry.completionTokens())
                    .latencyMs(entry.latencyMs())
                    .errorType(entry.errorType())
                    .build();

            requestLogRepository.save(requestLog);

            if (usageEventPublisher != null) {
                usageEventPublisher.publishUsageEvent(new UsageEvent(
                        entry.tenantId(),
                        entry.providerId(),
                        entry.model(),
                        entry.statusCode(),
                        entry.cacheHit(),
                        entry.failoverCount(),
                        entry.promptTokens(),
                        entry.completionTokens(),
                        entry.latencyMs(),
                        entry.errorType(),
                        Instant.now()
                ));
            }

        } catch (Exception e) {
            // NEVER let an audit log failure crash the application.
            // We log the error and move on.
            log.error("Failed to save usage log for tenant {}: {}", entry.tenantId(), e.getMessage());
        }
    }

    /**
     * Java Record as an immutable data transfer object.
     * All fields set at construction time — no setters, no mutation.
     *
     * Usage:
     *   asyncUsageLogger.log(new LogEntry(tenantId, "openai", "gpt-4o-mini",
     *       200, false, 0, 10, 50, 320, null));
     */
    public record LogEntry(
            UUID tenantId,
            String providerId,
            String model,
            int statusCode,
            boolean cacheHit,
            int failoverCount,
            int promptTokens,
            int completionTokens,
            int latencyMs,
            String errorType
    ) {}
}
