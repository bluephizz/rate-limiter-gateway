package com.bluephizz.gateway.limiter;

import com.bluephizz.common.Algorithm;
import com.bluephizz.common.FailureMode;
import com.bluephizz.common.PolicyRule;
import java.math.BigDecimal;

public record RateLimitRule(
        String key,
        Algorithm algorithm,
        Integer capacity,
        BigDecimal refillPerSecond,
        Long windowMs,
        Integer limitCount,
        FailureMode failureMode
) {
    public static RateLimitRule fromPolicy(PolicyRule rule, FailureMode defaultFailureMode) {
        return new RateLimitRule(
                rule.redisKey(),
                rule.algorithm(),
                rule.capacity(),
                rule.refillPerSecond(),
                rule.windowMs(),
                rule.limitCount(),
                rule.failureMode() != null ? rule.failureMode() : defaultFailureMode
        );
    }

    public int effectiveLimit() {
        return algorithm == Algorithm.TOKEN_BUCKET ? capacity : limitCount;
    }
}
