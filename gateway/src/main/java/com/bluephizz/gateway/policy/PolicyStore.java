package com.bluephizz.gateway.policy;

import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.TenantSnapshot;
import java.util.Optional;
import reactor.core.publisher.Mono;

public interface PolicyStore {
    /**
     * Returns true if this hashed key is already present in local cache as enabled/valid.
     * Used to decide whether the pre-auth IP limit runs before key lookup (ADR 001).
     */
    boolean isValidKeyCached(String keyHash);

    Mono<Optional<ApiKeyEntry>> lookupApiKey(String keyHash);

    Mono<Optional<TenantSnapshot>> lookupTenant(String tenantId);
}
