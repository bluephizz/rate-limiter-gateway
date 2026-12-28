package com.bluephizz.gateway.config;

import com.bluephizz.common.Algorithm;
import com.bluephizz.common.FailureMode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway")
public class GatewayProperties {

    private String instanceId = "gateway-local";
    private FailureMode defaultFailureMode = FailureMode.FAIL_OPEN;
    private long redisUnavailableRetryAfterSeconds = 5;
    private long cacheRefreshSeconds = 30;
    private long unknownKeyCacheTtlSeconds = 10;
    private long unknownKeyCacheMaxSize = 10_000;
    private StaticRuleConfig preAuthIpLimit = new StaticRuleConfig();
    private StaticRuleConfig authenticatedIpLimit = new StaticRuleConfig();
    private StaticPolicies staticPolicies = new StaticPolicies();

    public String getInstanceId() {
        return instanceId;
    }

    public void setInstanceId(String instanceId) {
        this.instanceId = instanceId;
    }

    public FailureMode getDefaultFailureMode() {
        return defaultFailureMode;
    }

    public void setDefaultFailureMode(FailureMode defaultFailureMode) {
        this.defaultFailureMode = defaultFailureMode;
    }

    public long getRedisUnavailableRetryAfterSeconds() {
        return redisUnavailableRetryAfterSeconds;
    }

    public void setRedisUnavailableRetryAfterSeconds(long redisUnavailableRetryAfterSeconds) {
        this.redisUnavailableRetryAfterSeconds = redisUnavailableRetryAfterSeconds;
    }

    public long getCacheRefreshSeconds() {
        return cacheRefreshSeconds;
    }

    public void setCacheRefreshSeconds(long cacheRefreshSeconds) {
        this.cacheRefreshSeconds = cacheRefreshSeconds;
    }

    public long getUnknownKeyCacheTtlSeconds() {
        return unknownKeyCacheTtlSeconds;
    }

    public void setUnknownKeyCacheTtlSeconds(long unknownKeyCacheTtlSeconds) {
        this.unknownKeyCacheTtlSeconds = unknownKeyCacheTtlSeconds;
    }

    public long getUnknownKeyCacheMaxSize() {
        return unknownKeyCacheMaxSize;
    }

    public void setUnknownKeyCacheMaxSize(long unknownKeyCacheMaxSize) {
        this.unknownKeyCacheMaxSize = unknownKeyCacheMaxSize;
    }

    public StaticRuleConfig getPreAuthIpLimit() {
        return preAuthIpLimit;
    }

    public void setPreAuthIpLimit(StaticRuleConfig preAuthIpLimit) {
        this.preAuthIpLimit = preAuthIpLimit;
    }

    public StaticRuleConfig getAuthenticatedIpLimit() {
        return authenticatedIpLimit;
    }

    public void setAuthenticatedIpLimit(StaticRuleConfig authenticatedIpLimit) {
        this.authenticatedIpLimit = authenticatedIpLimit;
    }

    public StaticPolicies getStaticPolicies() {
        return staticPolicies;
    }

    public void setStaticPolicies(StaticPolicies staticPolicies) {
        this.staticPolicies = staticPolicies;
    }

    public static class StaticRuleConfig {
        private boolean enabled = false;
        private Algorithm algorithm = Algorithm.SLIDING_WINDOW_LOG;
        private Integer capacity;
        private BigDecimal refillPerSecond;
        private Long windowMs = 60_000L;
        private Integer limitCount = 100;
        private FailureMode failureMode = FailureMode.FAIL_OPEN;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Algorithm getAlgorithm() {
            return algorithm;
        }

        public void setAlgorithm(Algorithm algorithm) {
            this.algorithm = algorithm;
        }

        public Integer getCapacity() {
            return capacity;
        }

        public void setCapacity(Integer capacity) {
            this.capacity = capacity;
        }

        public BigDecimal getRefillPerSecond() {
            return refillPerSecond;
        }

        public void setRefillPerSecond(BigDecimal refillPerSecond) {
            this.refillPerSecond = refillPerSecond;
        }

        public Long getWindowMs() {
            return windowMs;
        }

        public void setWindowMs(Long windowMs) {
            this.windowMs = windowMs;
        }

        public Integer getLimitCount() {
            return limitCount;
        }

        public void setLimitCount(Integer limitCount) {
            this.limitCount = limitCount;
        }

        public FailureMode getFailureMode() {
            return failureMode;
        }

        public void setFailureMode(FailureMode failureMode) {
            this.failureMode = failureMode;
        }
    }

    public static class StaticPolicies {
        private List<TenantConfig> tenants = new ArrayList<>();
        private List<ApiKeyConfig> apiKeys = new ArrayList<>();
        private List<PolicyConfig> policies = new ArrayList<>();

        public List<TenantConfig> getTenants() {
            return tenants;
        }

        public void setTenants(List<TenantConfig> tenants) {
            this.tenants = tenants;
        }

        public List<ApiKeyConfig> getApiKeys() {
            return apiKeys;
        }

        public void setApiKeys(List<ApiKeyConfig> apiKeys) {
            this.apiKeys = apiKeys;
        }

        public List<PolicyConfig> getPolicies() {
            return policies;
        }

        public void setPolicies(List<PolicyConfig> policies) {
            this.policies = policies;
        }
    }

    public static class TenantConfig {
        private String id;
        private String name;
        private boolean enabled = true;
        private long snapshotVersion = 1L;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getSnapshotVersion() {
            return snapshotVersion;
        }

        public void setSnapshotVersion(long snapshotVersion) {
            this.snapshotVersion = snapshotVersion;
        }
    }

    public static class ApiKeyConfig {
        private String keyHash;
        private String tenantId;
        private boolean enabled = true;
        private long version = 1L;

        public String getKeyHash() {
            return keyHash;
        }

        public void setKeyHash(String keyHash) {
            this.keyHash = keyHash;
        }

        public String getTenantId() {
            return tenantId;
        }

        public void setTenantId(String tenantId) {
            this.tenantId = tenantId;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getVersion() {
            return version;
        }

        public void setVersion(long version) {
            this.version = version;
        }
    }

    public static class PolicyConfig {
        private UUID id;
        private String tenantId;
        private String routeId;
        private Algorithm algorithm = Algorithm.TOKEN_BUCKET;
        private Integer capacity;
        private BigDecimal refillPerSecond;
        private Long windowMs;
        private Integer limitCount;
        private FailureMode failureMode;
        private long version = 1L;
        private boolean enabled = true;

        public UUID getId() {
            return id;
        }

        public void setId(UUID id) {
            this.id = id;
        }

        public String getTenantId() {
            return tenantId;
        }

        public void setTenantId(String tenantId) {
            this.tenantId = tenantId;
        }

        public String getRouteId() {
            return routeId;
        }

        public void setRouteId(String routeId) {
            this.routeId = routeId;
        }

        public Algorithm getAlgorithm() {
            return algorithm;
        }

        public void setAlgorithm(Algorithm algorithm) {
            this.algorithm = algorithm;
        }

        public Integer getCapacity() {
            return capacity;
        }

        public void setCapacity(Integer capacity) {
            this.capacity = capacity;
        }

        public BigDecimal getRefillPerSecond() {
            return refillPerSecond;
        }

        public void setRefillPerSecond(BigDecimal refillPerSecond) {
            this.refillPerSecond = refillPerSecond;
        }

        public Long getWindowMs() {
            return windowMs;
        }

        public void setWindowMs(Long windowMs) {
            this.windowMs = windowMs;
        }

        public Integer getLimitCount() {
            return limitCount;
        }

        public void setLimitCount(Integer limitCount) {
            this.limitCount = limitCount;
        }

        public FailureMode getFailureMode() {
            return failureMode;
        }

        public void setFailureMode(FailureMode failureMode) {
            this.failureMode = failureMode;
        }

        public long getVersion() {
            return version;
        }

        public void setVersion(long version) {
            this.version = version;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
