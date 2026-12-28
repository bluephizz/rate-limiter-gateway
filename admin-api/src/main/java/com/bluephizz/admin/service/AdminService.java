package com.bluephizz.admin.service;

import com.bluephizz.admin.publish.SnapshotPublisher;
import com.bluephizz.admin.store.AdminRepository;
import com.bluephizz.admin.store.AdminRepository.TenantRecord;
import com.bluephizz.common.Algorithm;
import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.ApiKeyHasher;
import com.bluephizz.common.FailureMode;
import com.bluephizz.common.PolicyRule;
import com.bluephizz.common.TenantSnapshot;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class AdminService {

    private static final Logger log = LoggerFactory.getLogger(AdminService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AdminRepository repository;
    private final SnapshotPublisher publisher;

    public AdminService(AdminRepository repository, SnapshotPublisher publisher) {
        this.repository = repository;
        this.publisher = publisher;
    }

    @Transactional
    public TenantRecord upsertTenant(String id, String name, boolean enabled) {
        TenantRecord tenant = repository.upsertTenant(id, name, enabled);
        afterCommit(() -> repository.loadSnapshot(tenant.id()).ifPresent(publisher::publishTenant));
        return tenant;
    }

    @Transactional
    public Optional<TenantRecord> disableTenant(String id) {
        Optional<TenantRecord> disabled = repository.disableTenant(id);
        disabled.ifPresent(t -> afterCommit(() ->
                publisher.publishTenant(TenantSnapshot.tombstone(t.id(), t.snapshotVersion()))));
        return disabled;
    }

    @Transactional(readOnly = true)
    public Optional<TenantRecord> getTenant(String id) {
        return repository.findTenant(id);
    }

    @Transactional(readOnly = true)
    public List<TenantRecord> listTenants() {
        return repository.listTenants();
    }

    @Transactional
    public CreatedApiKey createApiKey(String tenantId) {
        if (repository.findTenant(tenantId).isEmpty()) {
            throw new IllegalArgumentException("Tenant not found: " + tenantId);
        }
        String rawKey = generateRawKey();
        String keyHash = ApiKeyHasher.sha256Hex(rawKey);
        ApiKeyEntry entry = repository.insertApiKey(keyHash, tenantId, true);
        afterCommit(() -> publisher.publishApiKey(entry));
        return new CreatedApiKey(rawKey, entry);
    }

    @Transactional
    public Optional<ApiKeyEntry> disableApiKey(String keyHash) {
        Optional<ApiKeyEntry> disabled = repository.disableApiKey(keyHash);
        disabled.ifPresent(k -> afterCommit(() ->
                publisher.publishApiKey(ApiKeyEntry.tombstone(k.keyHash(), k.tenantId(), k.version()))));
        return disabled;
    }

    @Transactional(readOnly = true)
    public Optional<ApiKeyEntry> getApiKey(String keyHash) {
        return repository.findApiKey(keyHash);
    }

    @Transactional(readOnly = true)
    public List<ApiKeyEntry> listApiKeys(String tenantId) {
        return repository.listApiKeys(tenantId);
    }

    @Transactional
    public PolicyRule createPolicy(
            String tenantId, String routeId, Algorithm algorithm,
            Integer capacity, BigDecimal refillPerSecond, Long windowMs, Integer limitCount,
            FailureMode failureMode, boolean enabled
    ) {
        validatePolicyParams(algorithm, capacity, refillPerSecond, windowMs, limitCount);
        UUID id = UUID.randomUUID();
        repository.bumpTenantSnapshotVersion(tenantId);
        PolicyRule policy = repository.createPolicy(
                id, tenantId, normalizeRouteId(routeId), algorithm,
                capacity, refillPerSecond, windowMs, limitCount,
                failureMode != null ? failureMode : FailureMode.FAIL_OPEN, enabled);
        afterCommit(() -> repository.loadSnapshot(tenantId).ifPresent(publisher::publishTenant));
        return policy;
    }

    @Transactional
    public Optional<PolicyRule> updatePolicy(
            UUID id, String routeId, Algorithm algorithm,
            Integer capacity, BigDecimal refillPerSecond, Long windowMs, Integer limitCount,
            FailureMode failureMode, boolean enabled
    ) {
        validatePolicyParams(algorithm, capacity, refillPerSecond, windowMs, limitCount);
        Optional<PolicyRule> existing = repository.findPolicy(id);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        String tenantId = existing.get().tenantId();
        // Always lock/bump the tenant row before updating policies to avoid lock-order deadlocks.
        repository.bumpTenantSnapshotVersion(tenantId);
        Optional<PolicyRule> updated = repository.updatePolicy(
                id, normalizeRouteId(routeId), algorithm,
                capacity, refillPerSecond, windowMs, limitCount,
                failureMode != null ? failureMode : FailureMode.FAIL_OPEN, enabled);
        updated.ifPresent(p -> afterCommit(() -> repository.loadSnapshot(tenantId).ifPresent(publisher::publishTenant)));
        return updated;
    }

    @Transactional
    public Optional<PolicyRule> disablePolicy(UUID id) {
        Optional<PolicyRule> existing = repository.findPolicy(id);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        String tenantId = existing.get().tenantId();
        // Always lock/bump the tenant row before updating policies to avoid lock-order deadlocks.
        repository.bumpTenantSnapshotVersion(tenantId);
        Optional<PolicyRule> disabled = repository.disablePolicy(id);
        disabled.ifPresent(p -> afterCommit(() -> repository.loadSnapshot(tenantId).ifPresent(publisher::publishTenant)));
        return disabled;
    }

    @Transactional(readOnly = true)
    public Optional<PolicyRule> getPolicy(UUID id) {
        return repository.findPolicy(id);
    }

    @Transactional(readOnly = true)
    public List<PolicyRule> listPolicies(String tenantId) {
        return repository.listPolicies(tenantId);
    }

    @Scheduled(fixedDelayString = "${admin.reconcile-interval-ms:30000}")
    public void reconcileAll() {
        try {
            List<TenantRecord> tenants = repository.listTenants();
            for (TenantRecord t : tenants) {
                TenantSnapshot snapshot = t.enabled()
                        ? new TenantSnapshot(t.id(), t.name(), true, t.snapshotVersion(), repository.listPolicies(t.id()))
                        : TenantSnapshot.tombstone(t.id(), t.snapshotVersion());
                publisher.publishTenant(snapshot);
            }
            List<ApiKeyEntry> keys = repository.listApiKeys(null);
            for (ApiKeyEntry k : keys) {
                ApiKeyEntry entry = k.enabled()
                        ? k
                        : ApiKeyEntry.tombstone(k.keyHash(), k.tenantId(), k.version());
                publisher.publishApiKey(entry);
            }
            log.debug("Reconciled {} tenants and {} API keys to Redis", tenants.size(), keys.size());
        } catch (Exception e) {
            log.warn("Reconciliation publish failed: {}", e.getMessage());
        }
    }

    private void afterCommit(Runnable task) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        task.run();
                    } catch (Exception e) {
                        log.warn("Post-commit Redis publish failed (reconciliation will repair): {}", e.getMessage());
                    }
                }
            });
        } else {
            task.run();
        }
    }

    private void validatePolicyParams(
            Algorithm algorithm, Integer capacity, BigDecimal refillPerSecond, Long windowMs, Integer limitCount
    ) {
        if (algorithm == Algorithm.TOKEN_BUCKET) {
            if (capacity == null || capacity <= 0 || refillPerSecond == null || refillPerSecond.signum() <= 0) {
                throw new IllegalArgumentException("TOKEN_BUCKET requires positive capacity and refillPerSecond");
            }
        } else if (algorithm == Algorithm.SLIDING_WINDOW_LOG) {
            if (windowMs == null || windowMs <= 0 || limitCount == null || limitCount <= 0 || limitCount > 10_000) {
                throw new IllegalArgumentException(
                        "SLIDING_WINDOW_LOG requires positive windowMs and limitCount between 1 and 10000");
            }
        } else {
            throw new IllegalArgumentException("Unsupported algorithm");
        }
    }

    private String normalizeRouteId(String routeId) {
        return (routeId == null || routeId.isBlank()) ? null : routeId.trim();
    }

    private String generateRawKey() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return "rlg_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record CreatedApiKey(String apiKey, ApiKeyEntry entry) {
    }
}
