package com.bluephizz.common;

import java.math.BigDecimal;
import java.util.UUID;

public record PolicyRule(
        UUID id,
        String tenantId,
        String routeId,
        Algorithm algorithm,
        Integer capacity,
        BigDecimal refillPerSecond,
        Long windowMs,
        Integer limitCount,
        FailureMode failureMode,
        long version,
        boolean enabled
) {
    public String redisKey() {
        return "rl:" + tenantId + ":" + id + ":" + version;
    }
}
