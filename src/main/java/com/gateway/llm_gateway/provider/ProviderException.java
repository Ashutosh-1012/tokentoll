package com.gateway.llm_gateway.provider;

/**
 * Thrown when an upstream LLM provider call fails or returns an HTTP error.
 */
public class ProviderException extends RuntimeException {

    private final String providerName;
    private final int statusCode;
    private final boolean retryable;

    public ProviderException(String providerName, int statusCode, String message) {
        super(message);
        this.providerName = providerName;
        this.statusCode = statusCode;
        this.retryable = (statusCode == 429 || statusCode >= 500);
    }

    public ProviderException(String providerName, int statusCode, String message, Throwable cause) {
        super(message, cause);
        this.providerName = providerName;
        this.statusCode = statusCode;
        this.retryable = (statusCode == 429 || statusCode >= 500);
    }

    public String getProviderName() { return providerName; }
    public int getStatusCode()      { return statusCode; }
    public boolean isRetryable()    { return retryable; }
}
