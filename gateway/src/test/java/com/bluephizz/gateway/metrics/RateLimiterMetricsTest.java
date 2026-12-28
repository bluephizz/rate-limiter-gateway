package com.bluephizz.gateway.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.bluephizz.gateway.limiter.ResilientRateLimiter;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class RateLimiterMetricsTest {

    @Test
    void recordsBoundedMetricsWithoutApiKeyOrIpLabels() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RateLimiterMetrics metrics = new RateLimiterMetrics(registry);

        metrics.recordDecision("allowed", "orders", "TOKEN_BUCKET");
        metrics.recordDecision("denied", "search", "SLIDING_WINDOW_LOG");
        metrics.recordCheckDuration(1_500_000L, "allowed");
        metrics.recordBypassed();
        metrics.bindCircuitBreaker(CircuitBreakerRegistry.ofDefaults().circuitBreaker("redisLimiter"));
        metrics.bindCacheHitRate("tenant", () -> 0.85);

        assertThat(registry.find("ratelimiter.decisions").tags("outcome", "allowed", "route", "orders", "algorithm", "TOKEN_BUCKET").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.find("ratelimiter.bypassed").counter().count()).isEqualTo(1.0);
        assertThat(registry.find("ratelimiter.check.duration").timer().count()).isEqualTo(1L);
        assertThat(registry.find("ratelimiter.circuit.breaker.state").gauge().value()).isEqualTo(0.0);
        assertThat(registry.find("ratelimiter.cache.hit.rate").tag("cache", "tenant").gauge().value()).isEqualTo(0.85);

        // Ensure no unbounded identity labels exist
        registry.getMeters().forEach(meter ->
                meter.getId().getTags().forEach(tag ->
                        assertThat(tag.getKey()).isNotIn("apiKey", "api_key", "key", "ip", "clientIp", "tenantId", "tenant")));
    }
}
