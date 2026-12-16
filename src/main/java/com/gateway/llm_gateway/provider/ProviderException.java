package com.gateway.llm_gateway.provider;

/**
 * Thrown when an upstream LLM provider call fails, times out, or rejects the request.
 *
 * RETRY & FAILOVER POLICY (from component-design.md Section 5):
 *   Category      | Retry same provider? | Fail over to next? | Counts toward breaker?
 *   --------------+----------------------+--------------------+-----------------------
 *   TIMEOUT       | Yes (1 jittered)     | Yes                | Yes
 *   SERVER_ERROR  | Yes (1 jittered)     | Yes                | Yes
 *   RATE_LIMITED  | No (back off)        | Yes                | No (tracked via backoff)
 *   AUTH_CONFIG   | No (alert operator)  | Yes                | No
 *   BAD_REQUEST   | No                   | No (client fault)  | No
 *   UNKNOWN       | No                   | Yes                | Yes
 */
public class ProviderException extends RuntimeException {

    public enum ErrorCategory {
        TIMEOUT,
        RATE_LIMITED,
        SERVER_ERROR,
        BAD_REQUEST,
        AUTH_CONFIG,
        UNKNOWN
    }

    private final String providerName;
    private final int statusCode;
    private final ErrorCategory category;
    private final Integer retryAfterSeconds;

    public ProviderException(String providerName, int statusCode, String message) {
        this(providerName, statusCode, message, categorize(statusCode), null, null);
    }

    public ProviderException(String providerName, int statusCode, String message, Throwable cause) {
        this(providerName, statusCode, message, categorize(statusCode), null, cause);
    }

    public ProviderException(String providerName,
                             int statusCode,
                             String message,
                             ErrorCategory category,
                             Integer retryAfterSeconds,
                             Throwable cause) {
        super(message, cause);
        this.providerName = providerName;
        this.statusCode = statusCode;
        this.category = category != null ? category : categorize(statusCode);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public static ErrorCategory categorize(int statusCode) {
        if (statusCode == 408 || statusCode == 504) {
            return ErrorCategory.TIMEOUT;
        }
        if (statusCode == 429) {
            return ErrorCategory.RATE_LIMITED;
        }
        if (statusCode == 401 || statusCode == 403) {
            return ErrorCategory.AUTH_CONFIG;
        }
        if (statusCode >= 400 && statusCode < 500) {
            return ErrorCategory.BAD_REQUEST;
        }
        if (statusCode >= 500) {
            return ErrorCategory.SERVER_ERROR;
        }
        return ErrorCategory.UNKNOWN;
    }

    public String getProviderName()       { return providerName; }
    public int getStatusCode()            { return statusCode; }
    public ErrorCategory getCategory()    { return category; }
    public Integer getRetryAfterSeconds() { return retryAfterSeconds; }

    /** Only transient upstream faults (5xx and timeouts) are retried once on the same provider. */
    public boolean isRetrySameProvider() {
        return category == ErrorCategory.TIMEOUT || category == ErrorCategory.SERVER_ERROR;
    }

    /** True for any failure where trying a backup provider can still save the request. */
    public boolean isRetryable() {
        return category != ErrorCategory.BAD_REQUEST;
    }

    /** Only upstream outages/timeouts trip the circuit breaker (not client 400s). */
    public boolean countsTowardCircuitBreaker() {
        return category == ErrorCategory.TIMEOUT
                || category == ErrorCategory.SERVER_ERROR
                || category == ErrorCategory.UNKNOWN;
    }
}
