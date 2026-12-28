package com.bluephizz.gateway.metrics;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.DoubleSupplier;
import org.springframework.stereotype.Component;

/**
 * Bounded-cardinality metrics for the rate limiter gateway.
 * Never add API key, tenant ID, or client IP tags here.
 */
@Component
public class RateLimiterMetrics {

    private final MeterRegistry registry;
    private final Counter bypassedCounter;

    public RateLimiterMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.bypassedCounter = Counter.builder("ratelimiter.bypassed")
                .description("Requests bypassed due to fail-open degradation")
                .register(registry);
    }

    public void recordDecision(String outcome, String route, String algorithm) {
        Counter.builder("ratelimiter.decisions")
                .description("Rate limiter decisions by outcome, route, and algorithm")
                .tag("outcome", safeTag(outcome))
                .tag("route", safeTag(route))
                .tag("algorithm", safeTag(algorithm))
                .register(registry)
                .increment();
    }

    public void recordCheckDuration(long durationNanos, String outcome) {
        Timer.builder("ratelimiter.check.duration")
                .description("Rate limiter check latency")
                .tag("outcome", safeTag(outcome))
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofNanos(100_000L))
                .maximumExpectedValue(Duration.ofMillis(250))
                .register(registry)
                .record(durationNanos, TimeUnit.NANOSECONDS);
    }

    public void recordBypassed() {
        bypassedCounter.increment();
    }

    public void bindCircuitBreaker(CircuitBreaker breaker) {
        Gauge.builder("ratelimiter.circuit.breaker.state", breaker, b -> switch (b.getState()) {
                    case CLOSED -> 0.0;
                    case HALF_OPEN -> 1.0;
                    case OPEN, FORCED_OPEN -> 2.0;
                    default -> -1.0;
                })
                .description("Circuit breaker state: 0=CLOSED, 1=HALF_OPEN, 2=OPEN")
                .tag("name", breaker.getName())
                .register(registry);
    }

    public void bindCacheHitRate(String cacheName, DoubleSupplier hitRateSupplier) {
        Gauge.builder("ratelimiter.cache.hit.rate", hitRateSupplier, DoubleSupplier::getAsDouble)
                .description("Caffeine cache hit rate (0.0 to 1.0)")
                .tag("cache", safeTag(cacheName))
                .register(registry);
    }

    private String safeTag(String value) {
        return (value == null || value.isBlank()) ? "unknown" : value;
    }
}
