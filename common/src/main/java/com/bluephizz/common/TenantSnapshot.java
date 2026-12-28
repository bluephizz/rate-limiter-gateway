package com.bluephizz.common;

import java.util.List;

public record TenantSnapshot(
        String tenantId,
        String name,
        boolean enabled,
        long snapshotVersion,
        List<PolicyRule> policies
) {
    public TenantSnapshot {
        policies = policies == null ? List.of() : List.copyOf(policies);
    }

    public static TenantSnapshot tombstone(String tenantId, long snapshotVersion) {
        return new TenantSnapshot(tenantId, "", false, snapshotVersion, List.of());
    }
}
