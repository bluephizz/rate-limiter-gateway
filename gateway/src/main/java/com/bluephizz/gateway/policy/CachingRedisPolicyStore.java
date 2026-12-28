package com.bluephizz.gateway.policy;

import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.ConfigChangedEvent;
import com.bluephizz.common.TenantSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.AsyncCacheLoader;
import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Mono;

/**
 * Non-blocking Caffeine-backed policy store fed from Redis snapshots and Pub/Sub refreshes.
 * Positive entries (including tombstones) use refreshAfterWrite with NO expireAfterWrite,
 * so known tenants and keys keep their state during outages. Unknown keys are cached briefly
 * in a separate size-bounded negative cache.
 */
public class CachingRedisPolicyStore implements PolicyStore {

    private static final Logger log = LoggerFactory.getLogger(CachingRedisPolicyStore.class);

    private final ReactiveStringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final Duration commandTimeout;

    private final AsyncLoadingCache<String, TenantSnapshot> tenantCache;
    private final AsyncLoadingCache<String, ApiKeyEntry> keyCache;
    private final Cache<String, Boolean> unknownKeyCache;
    private final Cache<String, Boolean> unknownTenantCache;

    private final ConcurrentHashMap<String, TenantSnapshot> latestTenants = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ApiKeyEntry> latestKeys = new ConcurrentHashMap<>();

    public CachingRedisPolicyStore(
            ReactiveStringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            Duration refreshAfterWrite,
            Duration unknownKeyTtl,
            long unknownKeyMaxSize
    ) {
        this(redisTemplate, objectMapper, refreshAfterWrite, unknownKeyTtl, unknownKeyMaxSize, Duration.ofMillis(50));
    }

    public CachingRedisPolicyStore(
            ReactiveStringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            Duration refreshAfterWrite,
            Duration unknownKeyTtl,
            long unknownKeyMaxSize,
            Duration commandTimeout
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.commandTimeout = commandTimeout;

        this.unknownKeyCache = Caffeine.newBuilder()
                .expireAfterWrite(unknownKeyTtl)
                .maximumSize(unknownKeyMaxSize)
                .build();
        this.unknownTenantCache = Caffeine.newBuilder()
                .expireAfterWrite(unknownKeyTtl)
                .maximumSize(unknownKeyMaxSize)
                .build();

        this.tenantCache = Caffeine.newBuilder()
                .refreshAfterWrite(refreshAfterWrite)
                .recordStats()
                .buildAsync(new AsyncCacheLoader<String, TenantSnapshot>() {
                    @Override
                    public CompletableFuture<TenantSnapshot> asyncLoad(String tenantId, Executor executor) {
                        return loadTenantFromRedis(tenantId, null);
                    }

                    @Override
                    public CompletableFuture<TenantSnapshot> asyncReload(
                            String tenantId, TenantSnapshot oldValue, Executor executor
                    ) {
                        return loadTenantFromRedis(tenantId, oldValue)
                                .exceptionally(ex -> {
                                    log.warn("Keeping cached tenant snapshot for {} after refresh failure: {}",
                                            tenantId, ex.getMessage());
                                    return oldValue;
                                });
                    }
                });

        this.keyCache = Caffeine.newBuilder()
                .refreshAfterWrite(refreshAfterWrite)
                .recordStats()
                .buildAsync(new AsyncCacheLoader<String, ApiKeyEntry>() {
                    @Override
                    public CompletableFuture<ApiKeyEntry> asyncLoad(String keyHash, Executor executor) {
                        return loadApiKeyFromRedis(keyHash, null);
                    }

                    @Override
                    public CompletableFuture<ApiKeyEntry> asyncReload(
                            String keyHash, ApiKeyEntry oldValue, Executor executor
                    ) {
                        return loadApiKeyFromRedis(keyHash, oldValue)
                                .exceptionally(ex -> {
                                    log.warn("Keeping cached API key entry after refresh failure: {}", ex.getMessage());
                                    return oldValue;
                                });
                    }
                });
    }

    @Override
    public boolean isValidKeyCached(String keyHash) {
        CompletableFuture<ApiKeyEntry> fut = keyCache.getIfPresent(keyHash);
        if (fut == null || !fut.isDone() || fut.isCompletedExceptionally()) {
            return false;
        }
        ApiKeyEntry entry = fut.getNow(null);
        return entry != null && entry.enabled();
    }

    @Override
    public Mono<Optional<ApiKeyEntry>> lookupApiKey(String keyHash) {
        if (Boolean.TRUE.equals(unknownKeyCache.getIfPresent(keyHash))) {
            return Mono.just(Optional.empty());
        }
        CompletableFuture<ApiKeyEntry> future = keyCache.get(keyHash);
        return Mono.fromFuture(future)
                .map(Optional::ofNullable)
                .defaultIfEmpty(Optional.empty());
    }

    @Override
    public Mono<Optional<TenantSnapshot>> lookupTenant(String tenantId) {
        if (Boolean.TRUE.equals(unknownTenantCache.getIfPresent(tenantId))) {
            return Mono.just(Optional.empty());
        }
        CompletableFuture<TenantSnapshot> future = tenantCache.get(tenantId);
        return Mono.fromFuture(future)
                .map(Optional::ofNullable)
                .defaultIfEmpty(Optional.empty());
    }

    /**
     * Handles a Pub/Sub notification by refreshing (never evicting) the affected entry.
     */
    public void onConfigChanged(ConfigChangedEvent event) {
        if (event == null || event.type() == null || event.id() == null) {
            return;
        }
        if (ConfigChangedEvent.TYPE_TENANT.equals(event.type())) {
            TenantSnapshot cached = latestTenants.get(event.id());
            if (cached != null && event.version() > 0 && event.version() <= cached.snapshotVersion()) {
                log.debug("Skipping stale/duplicate tenant Pub/Sub event for {} (event={}, cached={})",
                        event.id(), event.version(), cached.snapshotVersion());
                return;
            }
            unknownTenantCache.invalidate(event.id());
            CompletableFuture<TenantSnapshot> existing = tenantCache.getIfPresent(event.id());
            if (existing != null) {
                tenantCache.synchronous().refresh(event.id());
            } else {
                tenantCache.get(event.id());
            }
        } else if (ConfigChangedEvent.TYPE_KEY.equals(event.type())) {
            ApiKeyEntry cached = latestKeys.get(event.id());
            if (cached != null && event.version() > 0 && event.version() <= cached.version()) {
                log.debug("Skipping stale/duplicate key Pub/Sub event (event={}, cached={})",
                        event.version(), cached.version());
                return;
            }
            unknownKeyCache.invalidate(event.id());
            CompletableFuture<ApiKeyEntry> existing = keyCache.getIfPresent(event.id());
            if (existing != null) {
                keyCache.synchronous().refresh(event.id());
            } else {
                keyCache.get(event.id());
            }
        }
    }

    private CompletableFuture<TenantSnapshot> loadTenantFromRedis(String tenantId, TenantSnapshot current) {
        return redisTemplate.opsForValue()
                .get(ConfigChangedEvent.tenantKey(tenantId))
                .timeout(commandTimeout)
                .map(json -> parse(json, TenantSnapshot.class))
                .map(incoming -> mergeTenant(tenantId, current, incoming))
                .switchIfEmpty(Mono.defer(() -> {
                    if (current != null) {
                        return Mono.just(current);
                    }
                    unknownTenantCache.put(tenantId, Boolean.TRUE);
                    return Mono.empty();
                }))
                .toFuture();
    }

    private CompletableFuture<ApiKeyEntry> loadApiKeyFromRedis(String keyHash, ApiKeyEntry current) {
        return redisTemplate.opsForValue()
                .get(ConfigChangedEvent.apiKeyKey(keyHash))
                .timeout(commandTimeout)
                .map(json -> parse(json, ApiKeyEntry.class))
                .map(incoming -> mergeKey(keyHash, current, incoming))
                .switchIfEmpty(Mono.defer(() -> {
                    if (current != null) {
                        return Mono.just(current);
                    }
                    unknownKeyCache.put(keyHash, Boolean.TRUE);
                    return Mono.empty();
                }))
                .toFuture();
    }

    TenantSnapshot mergeTenant(String tenantId, TenantSnapshot current, TenantSnapshot incoming) {
        unknownTenantCache.invalidate(tenantId);
        return latestTenants.compute(tenantId, (id, existing) -> {
            TenantSnapshot prev = existing;
            if (current != null && (prev == null || current.snapshotVersion() > prev.snapshotVersion())) {
                prev = current;
            }
            if (prev != null && incoming.snapshotVersion() < prev.snapshotVersion()) {
                log.debug("Ignoring stale tenant snapshot for {} (incoming={}, cached={})",
                        tenantId, incoming.snapshotVersion(), prev.snapshotVersion());
                return prev;
            }
            return incoming;
        });
    }

    ApiKeyEntry mergeKey(String keyHash, ApiKeyEntry current, ApiKeyEntry incoming) {
        unknownKeyCache.invalidate(keyHash);
        return latestKeys.compute(keyHash, (hash, existing) -> {
            ApiKeyEntry prev = existing;
            if (current != null && (prev == null || current.version() > prev.version())) {
                prev = current;
            }
            if (prev != null && incoming.version() < prev.version()) {
                log.debug("Ignoring stale API key entry (incoming={}, cached={})",
                        incoming.version(), prev.version());
                return prev;
            }
            return incoming;
        });
    }

    private <T> T parse(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize " + type.getSimpleName(), e);
        }
    }

    public Cache<String, Boolean> getUnknownKeyCache() {
        return unknownKeyCache;
    }

    public AsyncLoadingCache<String, TenantSnapshot> getTenantCache() {
        return tenantCache;
    }

    public AsyncLoadingCache<String, ApiKeyEntry> getKeyCache() {
        return keyCache;
    }
}
