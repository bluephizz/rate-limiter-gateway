package com.bluephizz.gateway.policy;

import static org.assertj.core.api.Assertions.assertThat;

import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.TenantSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

class CachingRedisPolicyStoreTest {

    @Test
    void concurrentMergeNeverRegressesTenantOrKeyVersion() throws Exception {
        CachingRedisPolicyStore store = new CachingRedisPolicyStore(
                Mockito.mock(ReactiveStringRedisTemplate.class),
                new ObjectMapper(),
                Duration.ofSeconds(30),
                Duration.ofSeconds(10),
                100
        );

        int threads = 32;
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            for (int i = 1; i <= threads; i++) {
                final long ver = i;
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(e);
                    }
                    store.mergeTenant("t1", null, new TenantSnapshot("t1", "v" + ver, true, ver, List.of()));
                    store.mergeKey("k1", null, new ApiKeyEntry("k1", "t1", ver % 2 == 0, ver));
                });
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        // Subsequent stale merge must return max version (32)
        TenantSnapshot latestTenant = store.mergeTenant("t1", null,
                new TenantSnapshot("t1", "stale", true, 1L, List.of()));
        assertThat(latestTenant.snapshotVersion()).isEqualTo(threads);

        ApiKeyEntry latestKey = store.mergeKey("k1", null,
                new ApiKeyEntry("k1", "t1", true, 1L));
        assertThat(latestKey.version()).isEqualTo(threads);
    }

    @Test
    void stalePubSubEventDoesNotQueryRedis() {
        ReactiveStringRedisTemplate redis = Mockito.mock(ReactiveStringRedisTemplate.class);
        CachingRedisPolicyStore store = new CachingRedisPolicyStore(
                redis, new ObjectMapper(), Duration.ofSeconds(30), Duration.ofSeconds(10), 100);

        store.mergeTenant("t9", null, new TenantSnapshot("t9", "v5", true, 5L, List.of()));
        store.mergeKey("h9", null, new ApiKeyEntry("h9", "t9", true, 5L));

        store.onConfigChanged(new com.bluephizz.common.ConfigChangedEvent("TENANT", "t9", 4L));
        store.onConfigChanged(new com.bluephizz.common.ConfigChangedEvent("TENANT", "t9", 5L));
        store.onConfigChanged(new com.bluephizz.common.ConfigChangedEvent("KEY", "h9", 3L));
        store.onConfigChanged(new com.bluephizz.common.ConfigChangedEvent("KEY", "h9", 5L));

        Mockito.verifyNoInteractions(redis);
    }
}
