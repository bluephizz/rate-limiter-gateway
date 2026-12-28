package com.bluephizz.gateway.limiter;

import java.util.List;
import reactor.core.publisher.Mono;

public interface RateLimiter {
    Mono<RateLimitDecision> check(List<RateLimitRule> rules);
}
