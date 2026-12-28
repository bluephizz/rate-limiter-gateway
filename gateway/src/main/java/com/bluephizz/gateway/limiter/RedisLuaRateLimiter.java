package com.bluephizz.gateway.limiter;

import com.bluephizz.common.Algorithm;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import reactor.core.publisher.Mono;

public class RedisLuaRateLimiter implements RateLimiter {

    public static final int MAX_SLIDING_WINDOW_LIMIT = 10_000;

    private final ReactiveStringRedisTemplate redisTemplate;
    private final RedisScript<List> script;
    private final String instanceNonce = UUID.randomUUID().toString().replace("-", "");
    private final AtomicLong seq = new AtomicLong();

    public RedisLuaRateLimiter(ReactiveStringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        DefaultRedisScript<List> redisScript = new DefaultRedisScript<>();
        redisScript.setLocation(new ClassPathResource("lua/rate_limit.lua"));
        redisScript.setResultType(List.class);
        this.script = redisScript;
    }

    @Override
    public Mono<RateLimitDecision> check(List<RateLimitRule> rules) {
        if (rules == null || rules.isEmpty()) {
            return Mono.just(RateLimitDecision.allowUnlimited());
        }

        List<String> keys = new ArrayList<>(rules.size());
        List<String> args = new ArrayList<>(2 + rules.size() * 3);
        args.add(String.valueOf(rules.size()));
        args.add(instanceNonce + "-" + seq.incrementAndGet());

        for (RateLimitRule rule : rules) {
            keys.add(rule.key());
            if (rule.algorithm() == Algorithm.TOKEN_BUCKET) {
                args.add("TB");
                args.add(String.valueOf(rule.capacity()));
                args.add(rule.refillPerSecond().toPlainString());
            } else if (rule.algorithm() == Algorithm.SLIDING_WINDOW_LOG) {
                if (rule.limitCount() == null || rule.limitCount() <= 0 || rule.limitCount() > MAX_SLIDING_WINDOW_LIMIT) {
                    return Mono.error(new IllegalArgumentException(
                            "Sliding window limit must be between 1 and " + MAX_SLIDING_WINDOW_LIMIT));
                }
                args.add("SW");
                args.add(String.valueOf(rule.limitCount()));
                args.add(String.valueOf(rule.windowMs()));
            } else {
                return Mono.error(new IllegalArgumentException("Unsupported algorithm: " + rule.algorithm()));
            }
        }

        return redisTemplate.execute(script, keys, args)
                .single()
                .map(this::toDecision);
    }

    private RateLimitDecision toDecision(List<?> raw) {
        boolean allowed = toLong(raw.get(0)) == 1L;
        int limit = (int) toLong(raw.get(1));
        int remaining = (int) toLong(raw.get(2));
        long resetMs = toLong(raw.get(3));
        long retryAfterMs = toLong(raw.get(4));
        String deniedRule = raw.size() > 5 && raw.get(5) != null ? String.valueOf(raw.get(5)) : "";
        return new RateLimitDecision(allowed, limit, remaining, resetMs, retryAfterMs, deniedRule, false);
    }

    private long toLong(Object val) {
        if (val instanceof Number n) {
            return n.longValue();
        }
        return Long.parseLong(String.valueOf(val));
    }
}
