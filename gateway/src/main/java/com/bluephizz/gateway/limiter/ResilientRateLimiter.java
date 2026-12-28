package com.bluephizz.gateway.limiter;

import com.bluephizz.common.FailureMode;
import com.bluephizz.gateway.metrics.RateLimiterMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

/**
 * Decorates a {@link RateLimiter} with a command timeout, Resilience4j circuit breaker,
 * and fail-open / fail-closed policy handling.
 */
public class ResilientRateLimiter implements RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(ResilientRateLimiter.class);

    private final RateLimiter delegate;
    private final CircuitBreaker circuitBreaker;
    private final Duration timeout;
    private final FailureMode defaultFailureMode;
    private final RateLimiterMetrics metrics;
    private final LongAdder bypassedRequests = new LongAdder();

    public ResilientRateLimiter(
            RateLimiter delegate,
            CircuitBreaker circuitBreaker,
            Duration timeout,
            FailureMode defaultFailureMode
    ) {
        this(delegate, circuitBreaker, timeout, defaultFailureMode, null);
    }

    public ResilientRateLimiter(
            RateLimiter delegate,
            CircuitBreaker circuitBreaker,
            Duration timeout,
            FailureMode defaultFailureMode,
            RateLimiterMetrics metrics
    ) {
        this.delegate = delegate;
        this.circuitBreaker = circuitBreaker;
        this.timeout = timeout;
        this.defaultFailureMode = defaultFailureMode != null ? defaultFailureMode : FailureMode.FAIL_OPEN;
        this.metrics = metrics;

        if (this.metrics != null) {
            this.metrics.bindCircuitBreaker(circuitBreaker);
        }

        this.circuitBreaker.getEventPublisher()
                .onStateTransition(event -> log.warn(
                        "Rate limiter circuit breaker '{}' transitioned: {}",
                        event.getCircuitBreakerName(),
                        event.getStateTransition()));
    }

    @Override
    public Mono<RateLimitDecision> check(List<RateLimitRule> rules) {
        if (rules == null || rules.isEmpty()) {
            return Mono.just(RateLimitDecision.allowUnlimited());
        }
        FailureMode effectiveMode = resolveEffectiveFailureMode(rules);
        long startNanos = System.nanoTime();
        return delegate.check(rules)
                .timeout(timeout)
                .transformDeferred(CircuitBreakerOperator.of(circuitBreaker))
                .doOnNext(d -> {
                    if (metrics != null) {
                        metrics.recordCheckDuration(System.nanoTime() - startNanos, d.allowed() ? "allowed" : "denied");
                    }
                })
                .onErrorResume(ex -> {
                    if (metrics != null) {
                        metrics.recordCheckDuration(System.nanoTime() - startNanos,
                                effectiveMode == FailureMode.FAIL_CLOSED ? "error" : "degraded");
                    }
                    return handleFailure(effectiveMode, ex);
                });
    }

    private Mono<RateLimitDecision> handleFailure(FailureMode effectiveMode, Throwable ex) {
        if (effectiveMode == FailureMode.FAIL_CLOSED) {
            log.warn("Rate limiter unavailable (fail-closed): {}", ex.toString());
            return Mono.error(new RateLimiterUnavailableException("Rate limiter unavailable", ex));
        }
        bypassedRequests.increment();
        if (metrics != null) {
            metrics.recordBypassed();
        }
        log.warn("Rate limiter unavailable (fail-open, bypassing): {}", ex.toString());
        return Mono.just(RateLimitDecision.degradedAllow());
    }

    public FailureMode resolveEffectiveFailureMode(List<RateLimitRule> rules) {
        for (RateLimitRule rule : rules) {
            if (rule.failureMode() == FailureMode.FAIL_CLOSED) {
                return FailureMode.FAIL_CLOSED;
            }
        }
        return defaultFailureMode;
    }

    public long getBypassedRequests() {
        return bypassedRequests.sum();
    }

    public CircuitBreaker getCircuitBreaker() {
        return circuitBreaker;
    }
}
