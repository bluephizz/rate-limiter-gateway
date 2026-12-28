package com.bluephizz.gateway.limiter;

import static org.assertj.core.api.Assertions.assertThat;

import com.bluephizz.common.Algorithm;
import com.bluephizz.common.FailureMode;
import io.lettuce.core.ClientOptions;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class RedisLuaRateLimiterIntegrationTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withExposedPorts(6379);

    private LettuceConnectionFactory factory1;
    private LettuceConnectionFactory factory2;
    private ReactiveStringRedisTemplate template1;
    private ReactiveStringRedisTemplate template2;
    private RedisLuaRateLimiter limiter1;
    private RedisLuaRateLimiter limiter2;

    @BeforeEach
    void setUp() {
        factory1 = createFactory();
        factory2 = createFactory();
        template1 = new ReactiveStringRedisTemplate(factory1);
        template2 = new ReactiveStringRedisTemplate(factory2);
        template1.getConnectionFactory().getReactiveConnection().serverCommands().flushAll().block();
        limiter1 = new RedisLuaRateLimiter(template1);
        limiter2 = new RedisLuaRateLimiter(template2);
    }

    @AfterEach
    void tearDown() {
        factory1.destroy();
        factory2.destroy();
    }

    private LettuceConnectionFactory createFactory() {
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration(
                REDIS.getHost(), REDIS.getMappedPort(6379));
        LettuceClientConfiguration clientConfig = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofSeconds(2))
                .clientOptions(ClientOptions.builder().build())
                .build();
        LettuceConnectionFactory factory = new LettuceConnectionFactory(config, clientConfig);
        factory.afterPropertiesSet();
        return factory;
    }

    @Test
    void slidingWindowAllowsExactly100OutOf500Concurrent() throws Exception {
        String key = "rl:t1:sw:" + UUID.randomUUID() + ":1";
        RateLimitRule rule = new RateLimitRule(
                key, Algorithm.SLIDING_WINDOW_LOG, null, null, 60_000L, 100, FailureMode.FAIL_OPEN);

        int allowed = runConcurrent(500, i -> limiter1.check(List.of(rule)).block().allowed());
        assertThat(allowed).isEqualTo(100);
    }

    @Test
    void tokenBucketAllowsExactly100OutOf500ConcurrentWithNegligibleRefill() throws Exception {
        String key = "rl:t1:tb:" + UUID.randomUUID() + ":1";
        RateLimitRule rule = new RateLimitRule(
                key, Algorithm.TOKEN_BUCKET, 100, new BigDecimal("0.0001"), null, null, FailureMode.FAIL_OPEN);

        int allowed = runConcurrent(500, i -> limiter1.check(List.of(rule)).block().allowed());
        assertThat(allowed).isEqualTo(100);
    }

    @Test
    void twoInstancesTogetherAllowExactly100OutOf500Concurrent() throws Exception {
        String key = "rl:t1:shared:" + UUID.randomUUID() + ":1";
        RateLimitRule rule = new RateLimitRule(
                key, Algorithm.SLIDING_WINDOW_LOG, null, null, 60_000L, 100, FailureMode.FAIL_OPEN);

        int allowed = runConcurrent(500, i -> {
            RedisLuaRateLimiter limiter = (i % 2 == 0) ? limiter1 : limiter2;
            return limiter.check(List.of(rule)).block().allowed();
        });
        assertThat(allowed).isEqualTo(100);
    }

    @Test
    void deniedByOneTierConsumesNothingFromOtherTiers() {
        String tenantKey = "rl:t1:tenant:" + UUID.randomUUID() + ":1";
        String routeKey = "rl:t1:route:" + UUID.randomUUID() + ":1";
        RateLimitRule tenantRule = new RateLimitRule(
                tenantKey, Algorithm.SLIDING_WINDOW_LOG, null, null, 60_000L, 5, FailureMode.FAIL_OPEN);
        RateLimitRule routeRule = new RateLimitRule(
                routeKey, Algorithm.SLIDING_WINDOW_LOG, null, null, 60_000L, 1, FailureMode.FAIL_OPEN);

        RateLimitDecision first = limiter1.check(List.of(tenantRule, routeRule)).block();
        assertThat(first.allowed()).isTrue();
        assertThat(first.remaining()).isEqualTo(0);

        // Second call is denied by routeRule (limit 1); tenantRule must NOT be incremented.
        RateLimitDecision second = limiter1.check(List.of(tenantRule, routeRule)).block();
        assertThat(second.allowed()).isFalse();
        assertThat(second.deniedRule()).isEqualTo(routeKey);
        assertThat(second.retryAfterSeconds()).isGreaterThanOrEqualTo(1);

        // Calling only tenantRule must still have 4 remaining (5 - 1 = 4).
        RateLimitDecision tenantOnly = limiter1.check(List.of(tenantRule)).block();
        assertThat(tenantOnly.allowed()).isTrue();
        assertThat(tenantOnly.remaining()).isEqualTo(3);
    }

    @Test
    void tokenBucketRefillsOverTime() throws Exception {
        String key = "rl:t1:refill:" + UUID.randomUUID() + ":1";
        RateLimitRule rule = new RateLimitRule(
                key, Algorithm.TOKEN_BUCKET, 2, new BigDecimal("5"), null, null, FailureMode.FAIL_OPEN);

        assertThat(limiter1.check(List.of(rule)).block().allowed()).isTrue();
        assertThat(limiter1.check(List.of(rule)).block().allowed()).isTrue();
        assertThat(limiter1.check(List.of(rule)).block().allowed()).isFalse();

        // At 5 tokens/sec, 250ms refills at least 1 token.
        Thread.sleep(250);
        assertThat(limiter1.check(List.of(rule)).block().allowed()).isTrue();
    }

    @Test
    void slidingWindowExpiresOldEntriesAtWindowBoundary() throws Exception {
        String key = "rl:t1:boundary:" + UUID.randomUUID() + ":1";
        RateLimitRule rule = new RateLimitRule(
                key, Algorithm.SLIDING_WINDOW_LOG, null, null, 200L, 2, FailureMode.FAIL_OPEN);

        assertThat(limiter1.check(List.of(rule)).block().allowed()).isTrue();
        assertThat(limiter1.check(List.of(rule)).block().allowed()).isTrue();
        assertThat(limiter1.check(List.of(rule)).block().allowed()).isFalse();

        Thread.sleep(250);
        assertThat(limiter1.check(List.of(rule)).block().allowed()).isTrue();
    }

    @Test
    void slidingWindowRejectsLimitAbove10000() {
        RateLimitRule rule = new RateLimitRule(
                "rl:t1:too-big:1", Algorithm.SLIDING_WINDOW_LOG, null, null, 60_000L, 10_001, FailureMode.FAIL_OPEN);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> limiter1.check(List.of(rule)).block())
                .isInstanceOf(IllegalArgumentException.class);
    }

    private int runConcurrent(int total, java.util.function.IntPredicate task) throws Exception {
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch ready = new CountDownLatch(total);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>(total);

        try {
            for (int i = 0; i < total; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        if (task.test(idx)) {
                            allowed.incrementAndGet();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                }));
            }
            assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
            return allowed.get();
        } finally {
            pool.shutdownNow();
        }
    }
}
