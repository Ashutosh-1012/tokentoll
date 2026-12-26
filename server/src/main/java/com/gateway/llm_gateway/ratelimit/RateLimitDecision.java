package com.gateway.llm_gateway.ratelimit;

/**
 * Result of a pre-flight rate-limit and monthly-budget evaluation for a tenant request.
 */
public record RateLimitDecision(
        boolean allowed,
        LimitType limitType,
        int rpmLimit,
        long rpmRemaining,
        int tpmLimit,
        long tpmRemaining,
        long retryAfterSeconds,
        boolean fallbackUsed,
        RateLimitReservation reservation,
        String detailMessage
) {
    public enum LimitType {
        NONE,
        RPM,
        TPM,
        MONTHLY_BUDGET
    }

    public static RateLimitDecision allowed(int rpmLimit,
                                            long rpmRemaining,
                                            int tpmLimit,
                                            long tpmRemaining,
                                            boolean fallbackUsed,
                                            RateLimitReservation reservation) {
        return new RateLimitDecision(
                true, LimitType.NONE, rpmLimit, rpmRemaining, tpmLimit, tpmRemaining,
                0L, fallbackUsed, reservation, null
        );
    }

    public static RateLimitDecision rejected(LimitType limitType,
                                             int rpmLimit,
                                             long rpmRemaining,
                                             int tpmLimit,
                                             long tpmRemaining,
                                             long retryAfterSeconds,
                                             boolean fallbackUsed,
                                             String detailMessage) {
        return new RateLimitDecision(
                false, limitType, rpmLimit, rpmRemaining, tpmLimit, tpmRemaining,
                Math.max(1L, retryAfterSeconds), fallbackUsed, null, detailMessage
        );
    }
}
