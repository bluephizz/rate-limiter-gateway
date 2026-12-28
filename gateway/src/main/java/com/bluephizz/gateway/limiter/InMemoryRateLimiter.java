package com.bluephizz.gateway.limiter;

import com.bluephizz.common.Algorithm;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import reactor.core.publisher.Mono;

/**
 * In-memory single-node rate limiter used in Phase 1 before Phase 2 introduces Redis Lua execution.
 */
public class InMemoryRateLimiter implements RateLimiter {

    private static final class BucketState {
        double tokens;
        long lastRefillMicros;

        BucketState(double tokens, long lastRefillMicros) {
            this.tokens = tokens;
            this.lastRefillMicros = lastRefillMicros;
        }
    }

    private final ConcurrentHashMap<String, BucketState> buckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Deque<Long>> windows = new ConcurrentHashMap<>();

    @Override
    public synchronized Mono<RateLimitDecision> check(List<RateLimitRule> rules) {
        if (rules == null || rules.isEmpty()) {
            return Mono.just(RateLimitDecision.allowUnlimited());
        }

        long nowMicros = System.currentTimeMillis() * 1000L;
        long nowMs = nowMicros / 1000L;

        List<RuleEval> evals = new ArrayList<>(rules.size());
        boolean allAllowed = true;

        for (RateLimitRule rule : rules) {
            RuleEval eval = evaluateOnly(rule, nowMicros, nowMs);
            evals.add(eval);
            if (!eval.allowed) {
                allAllowed = false;
            }
        }

        if (allAllowed) {
            for (int i = 0; i < rules.size(); i++) {
                commit(rules.get(i), evals.get(i), nowMicros, nowMs);
            }
            RuleEval mostRestrictive = evals.get(0);
            for (int i = 1; i < evals.size(); i++) {
                RuleEval candidate = evals.get(i);
                if (candidate.remainingAfter < mostRestrictive.remainingAfter
                        || (candidate.remainingAfter == mostRestrictive.remainingAfter
                        && candidate.resetMsAfter > mostRestrictive.resetMsAfter)) {
                    mostRestrictive = candidate;
                }
            }
            return Mono.just(new RateLimitDecision(
                    true,
                    mostRestrictive.limit,
                    mostRestrictive.remainingAfter,
                    mostRestrictive.resetMsAfter,
                    0L,
                    "",
                    false
            ));
        }

        RuleEval worstDenied = null;
        for (RuleEval eval : evals) {
            if (!eval.allowed) {
                if (worstDenied == null || eval.retryAfterMs > worstDenied.retryAfterMs) {
                    worstDenied = eval;
                }
            }
        }
        return Mono.just(new RateLimitDecision(
                false,
                worstDenied.limit,
                worstDenied.remainingIfDenied,
                worstDenied.resetMsIfDenied,
                worstDenied.retryAfterMs,
                worstDenied.ruleKey,
                false
        ));
    }

    private RuleEval evaluateOnly(RateLimitRule rule, long nowMicros, long nowMs) {
        if (rule.algorithm() == Algorithm.TOKEN_BUCKET) {
            int capacity = rule.capacity();
            double refillPerSec = rule.refillPerSecond().doubleValue();
            BucketState state = buckets.get(rule.key());
            double tokens = capacity;
            if (state != null) {
                long elapsedMicros = Math.max(0L, nowMicros - state.lastRefillMicros);
                tokens = Math.min(capacity, state.tokens + (elapsedMicros / 1_000_000.0) * refillPerSec);
            }
            if (tokens >= 1.0) {
                double after = tokens - 1.0;
                long resetMs = (long) Math.ceil(((capacity - after) / refillPerSec) * 1000.0);
                return new RuleEval(rule.key(), true, capacity, (int) Math.floor(after), resetMs, 0, 0L, 0L, tokens);
            }
            long retryAfterMs = (long) Math.ceil(((1.0 - tokens) / refillPerSec) * 1000.0);
            long resetMs = (long) Math.ceil(((capacity - tokens) / refillPerSec) * 1000.0);
            return new RuleEval(rule.key(), false, capacity, 0, 0L, 0, resetMs, Math.max(1L, retryAfterMs), tokens);
        }

        int limit = rule.limitCount();
        long windowMs = rule.windowMs();
        long cutoff = nowMs - windowMs;
        Deque<Long> entries = windows.computeIfAbsent(rule.key(), k -> new ArrayDeque<>());
        while (!entries.isEmpty() && entries.peekFirst() <= cutoff) {
            entries.pollFirst();
        }
        int count = entries.size();
        if (count < limit) {
            long oldest = entries.isEmpty() ? nowMs : entries.peekFirst();
            long resetMs = Math.max(0L, (oldest + windowMs) - nowMs);
            return new RuleEval(rule.key(), true, limit, limit - (count + 1), resetMs, 0, 0L, 0L, 0.0);
        }
        long oldest = entries.peekFirst();
        long retryAfterMs = Math.max(1L, (oldest + windowMs) - nowMs);
        return new RuleEval(rule.key(), false, limit, 0, 0L, 0, retryAfterMs, retryAfterMs, 0.0);
    }

    private void commit(RateLimitRule rule, RuleEval eval, long nowMicros, long nowMs) {
        if (rule.algorithm() == Algorithm.TOKEN_BUCKET) {
            buckets.put(rule.key(), new BucketState(Math.max(0.0, eval.tokensBefore - 1.0), nowMicros));
        } else {
            Deque<Long> entries = windows.computeIfAbsent(rule.key(), k -> new ArrayDeque<>());
            entries.addLast(nowMs);
        }
    }

    private record RuleEval(
            String ruleKey,
            boolean allowed,
            int limit,
            int remainingAfter,
            long resetMsAfter,
            int remainingIfDenied,
            long resetMsIfDenied,
            long retryAfterMs,
            double tokensBefore
    ) {
    }
}
