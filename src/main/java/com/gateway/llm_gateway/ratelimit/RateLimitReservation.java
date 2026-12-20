package com.gateway.llm_gateway.ratelimit;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tracks an in-flight pre-flight TPM token reservation so post-flight
 * reconciliation (refunding unused tokens or rolling back on failure/cache-hit)
 * executes at most once.
 */
public final class RateLimitReservation {

    private final UUID tenantId;
    private final long reservedTokens;
    private final int tpmLimit;
    private final boolean fallbackUsed;
    private final AtomicBoolean reconciled = new AtomicBoolean(false);

    public RateLimitReservation(UUID tenantId, long reservedTokens, int tpmLimit, boolean fallbackUsed) {
        this.tenantId = tenantId;
        this.reservedTokens = reservedTokens;
        this.tpmLimit = tpmLimit;
        this.fallbackUsed = fallbackUsed;
    }

    public UUID tenantId() {
        return tenantId;
    }

    public long reservedTokens() {
        return reservedTokens;
    }

    public int tpmLimit() {
        return tpmLimit;
    }

    public boolean fallbackUsed() {
        return fallbackUsed;
    }

    /**
     * Atomically transitions this reservation to reconciled state.
     *
     * @return true if this caller won the transition and should apply reconciliation
     */
    public boolean markReconciled() {
        return reconciled.compareAndSet(false, true);
    }

    public boolean isReconciled() {
        return reconciled.get();
    }
}
