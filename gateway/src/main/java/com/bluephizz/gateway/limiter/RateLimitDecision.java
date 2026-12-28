package com.bluephizz.gateway.limiter;

public record RateLimitDecision(
        boolean allowed,
        int limit,
        int remaining,
        long resetMs,
        long retryAfterMs,
        String deniedRule,
        boolean degraded
) {
    public long resetSeconds() {
        if (resetMs <= 0) {
            return 0L;
        }
        return (resetMs + 999L) / 1000L;
    }

    public long retryAfterSeconds() {
        if (retryAfterMs <= 0) {
            return 1L;
        }
        return Math.max(1L, (retryAfterMs + 999L) / 1000L);
    }

    public static RateLimitDecision allowUnlimited() {
        return new RateLimitDecision(true, 0, 0, 0L, 0L, "", false);
    }

    public static RateLimitDecision degradedAllow() {
        return new RateLimitDecision(true, 0, 0, 0L, 0L, "", true);
    }
}
