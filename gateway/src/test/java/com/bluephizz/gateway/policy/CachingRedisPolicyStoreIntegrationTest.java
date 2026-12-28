package com.bluephizz.gateway.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.bluephizz.common.Algorithm;
import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.ApiKeyHasher;
import com.bluephizz.common.ConfigChangedEvent;
import com.bluephizz.common.FailureMode;
import com.bluephizz.common.PolicyRule;
import com.bluephizz.common.TenantSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.listener.ReactiveRedisMessageListenerContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class CachingRedisPolicyStoreIntegrationTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withExposedPorts(6379);

    private final ObjectMapper mapper = new ObjectMapper();
    private LettuceConnectionFactory factory;
    private ReactiveStringRedisTemplate redis;
    private ReactiveRedisMessageListenerContainer container1;
    private ReactiveRedisMessageListenerContainer container2;
    private CachingRedisPolicyStore store1;
    private CachingRedisPolicyStore store2;
    private ConfigChangeSubscriber sub1;
    private ConfigChangeSubscriber sub2;

    @BeforeEach
    void setUp() {
        RedisStandaloneConfiguration cfg = new RedisStandaloneConfiguration(
                REDIS.getHost(), REDIS.getMappedPort(6379));
        factory = new LettuceConnectionFactory(cfg);
        factory.afterPropertiesSet();
        redis = new ReactiveStringRedisTemplate(factory);
        redis.getConnectionFactory().getReactiveConnection().serverCommands().flushAll().block();

        container1 = new ReactiveRedisMessageListenerContainer(factory);
        container2 = new ReactiveRedisMessageListenerContainer(factory);
        store1 = new CachingRedisPolicyStore(redis, mapper, Duration.ofSeconds(1), Duration.ofSeconds(10), 100);
        store2 = new CachingRedisPolicyStore(redis, mapper, Duration.ofSeconds(1), Duration.ofSeconds(10), 100);
        sub1 = new ConfigChangeSubscriber(container1, store1, mapper);
        sub2 = new ConfigChangeSubscriber(container2, store2, mapper);
        sub1.start();
        sub2.start();
    }

    @AfterEach
    void tearDown() {
        sub1.stop();
        sub2.stop();
        container1.destroyLater().block();
        container2.destroyLater().block();
        factory.destroy();
    }

    @Test
    void pubSubRefreshesBothReplicasWithin2Seconds() throws Exception {
        PolicyRule p1 = new PolicyRule(UUID.randomUUID(), "t1", "orders", Algorithm.TOKEN_BUCKET,
                10, BigDecimal.ONE, null, null, FailureMode.FAIL_OPEN, 1, true);
        TenantSnapshot v1 = new TenantSnapshot("t1", "Tenant 1", true, 1L, List.of(p1));
        redis.opsForValue().set(ConfigChangedEvent.tenantKey("t1"), mapper.writeValueAsString(v1)).block();

        assertThat(store1.lookupTenant("t1").block().get().snapshotVersion()).isEqualTo(1L);
        assertThat(store2.lookupTenant("t1").block().get().snapshotVersion()).isEqualTo(1L);

        // Update to version 2 and publish Pub/Sub event
        PolicyRule p2 = new PolicyRule(p1.id(), "t1", "orders", Algorithm.TOKEN_BUCKET,
                50, BigDecimal.TEN, null, null, FailureMode.FAIL_OPEN, 2, true);
        TenantSnapshot v2 = new TenantSnapshot("t1", "Tenant 1", true, 2L, List.of(p2));
        redis.opsForValue().set(ConfigChangedEvent.tenantKey("t1"), mapper.writeValueAsString(v2)).block();
        ConfigChangedEvent event = new ConfigChangedEvent(ConfigChangedEvent.TYPE_TENANT, "t1", 2L);
        redis.convertAndSend(ConfigChangedEvent.CHANNEL, mapper.writeValueAsString(event)).block();

        await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
            assertThat(store1.lookupTenant("t1").block().get().snapshotVersion()).isEqualTo(2L);
            assertThat(store2.lookupTenant("t1").block().get().snapshotVersion()).isEqualTo(2L);
        });
    }

    @Test
    void withoutPubSubChangeAppliesWithinRefreshCycle() throws Exception {
        TenantSnapshot v1 = new TenantSnapshot("t2", "Tenant 2", true, 1L, List.of());
        redis.opsForValue().set(ConfigChangedEvent.tenantKey("t2"), mapper.writeValueAsString(v1)).block();
        assertThat(store1.lookupTenant("t2").block().get().snapshotVersion()).isEqualTo(1L);

        // Update Redis WITHOUT publishing Pub/Sub message
        TenantSnapshot v2 = new TenantSnapshot("t2", "Tenant 2 Updated", true, 2L, List.of());
        redis.opsForValue().set(ConfigChangedEvent.tenantKey("t2"), mapper.writeValueAsString(v2)).block();

        // Store has refreshAfterWrite=1s; trigger reads so Caffeine schedules async reload
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
            Optional<TenantSnapshot> snap = store1.lookupTenant("t2").block();
            assertThat(snap).isPresent();
            assertThat(snap.get().snapshotVersion()).isEqualTo(2L);
        });
    }

    @Test
    void revokedKeyTombstoneReplacesCachedEntryAndIgnoresOlderVersion() throws Exception {
        String keyHash = ApiKeyHasher.sha256Hex("secret-key-1");
        ApiKeyEntry active = new ApiKeyEntry(keyHash, "t1", true, 1L);
        redis.opsForValue().set(ConfigChangedEvent.apiKeyKey(keyHash), mapper.writeValueAsString(active)).block();

        assertThat(store1.lookupApiKey(keyHash).block().get().enabled()).isTrue();
        assertThat(store1.isValidKeyCached(keyHash)).isTrue();

        // Publish tombstone (version 2)
        ApiKeyEntry tombstone = ApiKeyEntry.tombstone(keyHash, "t1", 2L);
        redis.opsForValue().set(ConfigChangedEvent.apiKeyKey(keyHash), mapper.writeValueAsString(tombstone)).block();
        redis.convertAndSend(ConfigChangedEvent.CHANNEL,
                mapper.writeValueAsString(new ConfigChangedEvent(ConfigChangedEvent.TYPE_KEY, keyHash, 2L))).block();

        await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
            assertThat(store1.lookupApiKey(keyHash).block().get().enabled()).isFalse();
            assertThat(store1.isValidKeyCached(keyHash)).isFalse();
        });

        // Attempt to resurrect with older version 1 and force synchronous completion of the reload
        // so the test proves the version guard actually ran and rejected version 1.
        redis.opsForValue().set(ConfigChangedEvent.apiKeyKey(keyHash), mapper.writeValueAsString(active)).block();
        store1.getKeyCache().synchronous().refresh(keyHash).get(5, java.util.concurrent.TimeUnit.SECONDS);

        assertThat(store1.lookupApiKey(keyHash).block().get().enabled()).isFalse();
        assertThat(store1.lookupApiKey(keyHash).block().get().version()).isEqualTo(2L);
    }

    @Test
    void unknownKeyIsNegativeCachedBriefly() {
        String missing = ApiKeyHasher.sha256Hex("does-not-exist");
        assertThat(store1.lookupApiKey(missing).block()).isEmpty();
        assertThat(store1.getUnknownKeyCache().getIfPresent(missing)).isTrue();
    }
}
