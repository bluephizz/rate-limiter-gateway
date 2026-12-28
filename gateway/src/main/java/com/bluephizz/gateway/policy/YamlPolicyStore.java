package com.bluephizz.gateway.policy;

import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.PolicyRule;
import com.bluephizz.common.TenantSnapshot;
import com.bluephizz.gateway.config.GatewayProperties;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import reactor.core.publisher.Mono;

public class YamlPolicyStore implements PolicyStore {

    private final Map<String, ApiKeyEntry> apiKeys = new ConcurrentHashMap<>();
    private final Map<String, TenantSnapshot> tenants = new ConcurrentHashMap<>();

    public YamlPolicyStore(GatewayProperties properties) {
        GatewayProperties.StaticPolicies staticPolicies = properties.getStaticPolicies();
        Map<String, List<PolicyRule>> byTenant = staticPolicies.getPolicies().stream()
                .map(p -> new PolicyRule(
                        p.getId(),
                        p.getTenantId(),
                        p.getRouteId(),
                        p.getAlgorithm(),
                        p.getCapacity(),
                        p.getRefillPerSecond(),
                        p.getWindowMs(),
                        p.getLimitCount(),
                        p.getFailureMode() != null ? p.getFailureMode() : properties.getDefaultFailureMode(),
                        p.getVersion(),
                        p.isEnabled()
                ))
                .collect(Collectors.groupingBy(PolicyRule::tenantId));

        for (GatewayProperties.TenantConfig t : staticPolicies.getTenants()) {
            tenants.put(t.getId(), new TenantSnapshot(
                    t.getId(),
                    t.getName(),
                    t.isEnabled(),
                    t.getSnapshotVersion(),
                    byTenant.getOrDefault(t.getId(), List.of())
            ));
        }

        for (GatewayProperties.ApiKeyConfig k : staticPolicies.getApiKeys()) {
            apiKeys.put(k.getKeyHash(), new ApiKeyEntry(
                    k.getKeyHash(),
                    k.getTenantId(),
                    k.isEnabled(),
                    k.getVersion()
            ));
        }
    }

    @Override
    public boolean isValidKeyCached(String keyHash) {
        ApiKeyEntry entry = apiKeys.get(keyHash);
        return entry != null && entry.enabled();
    }

    @Override
    public Mono<Optional<ApiKeyEntry>> lookupApiKey(String keyHash) {
        return Mono.just(Optional.ofNullable(apiKeys.get(keyHash)));
    }

    @Override
    public Mono<Optional<TenantSnapshot>> lookupTenant(String tenantId) {
        return Mono.just(Optional.ofNullable(tenants.get(tenantId)));
    }
}
