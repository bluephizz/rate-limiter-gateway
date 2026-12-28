package com.bluephizz.admin.store;

import com.bluephizz.common.Algorithm;
import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.FailureMode;
import com.bluephizz.common.PolicyRule;
import com.bluephizz.common.TenantSnapshot;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AdminRepository {

    private final JdbcTemplate jdbc;

    public AdminRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public TenantRecord upsertTenant(String id, String name, boolean enabled) {
        return jdbc.queryForObject("""
                INSERT INTO tenants (id, name, enabled, snapshot_version)
                VALUES (?, ?, ?, 1)
                ON CONFLICT (id) DO UPDATE
                  SET name = EXCLUDED.name,
                      enabled = EXCLUDED.enabled,
                      snapshot_version = tenants.snapshot_version + 1
                RETURNING id, name, enabled, snapshot_version
                """, this::mapTenant, id, name, enabled);
    }

    public Optional<TenantRecord> disableTenant(String id) {
        List<TenantRecord> rows = jdbc.query("""
                UPDATE tenants
                   SET enabled = FALSE,
                       snapshot_version = snapshot_version + 1
                 WHERE id = ?
                RETURNING id, name, enabled, snapshot_version
                """, this::mapTenant, id);
        return rows.stream().findFirst();
    }

    public Optional<TenantRecord> findTenant(String id) {
        return jdbc.query("SELECT id, name, enabled, snapshot_version FROM tenants WHERE id = ?",
                this::mapTenant, id).stream().findFirst();
    }

    public List<TenantRecord> listTenants() {
        return jdbc.query("SELECT id, name, enabled, snapshot_version FROM tenants ORDER BY id",
                this::mapTenant);
    }

    public long bumpTenantSnapshotVersion(String tenantId) {
        Long ver = jdbc.queryForObject("""
                UPDATE tenants
                   SET snapshot_version = snapshot_version + 1
                 WHERE id = ?
                RETURNING snapshot_version
                """, Long.class, tenantId);
        if (ver == null) {
            throw new IllegalArgumentException("Tenant not found: " + tenantId);
        }
        return ver;
    }

    public ApiKeyEntry insertApiKey(String keyHash, String tenantId, boolean enabled) {
        return jdbc.queryForObject("""
                INSERT INTO api_keys (key_hash, tenant_id, enabled, version)
                VALUES (?, ?, ?, 1)
                RETURNING key_hash, tenant_id, enabled, version
                """, this::mapApiKey, keyHash, tenantId, enabled);
    }

    public Optional<ApiKeyEntry> disableApiKey(String keyHash) {
        List<ApiKeyEntry> rows = jdbc.query("""
                UPDATE api_keys
                   SET enabled = FALSE,
                       version = version + 1
                 WHERE key_hash = ?
                RETURNING key_hash, tenant_id, enabled, version
                """, this::mapApiKey, keyHash);
        return rows.stream().findFirst();
    }

    public Optional<ApiKeyEntry> findApiKey(String keyHash) {
        return jdbc.query("SELECT key_hash, tenant_id, enabled, version FROM api_keys WHERE key_hash = ?",
                this::mapApiKey, keyHash).stream().findFirst();
    }

    public List<ApiKeyEntry> listApiKeys(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return jdbc.query("SELECT key_hash, tenant_id, enabled, version FROM api_keys ORDER BY tenant_id, key_hash",
                    this::mapApiKey);
        }
        return jdbc.query(
                "SELECT key_hash, tenant_id, enabled, version FROM api_keys WHERE tenant_id = ? ORDER BY key_hash",
                this::mapApiKey, tenantId);
    }

    public PolicyRule createPolicy(
            UUID id, String tenantId, String routeId, Algorithm algorithm,
            Integer capacity, BigDecimal refillPerSecond, Long windowMs, Integer limitCount,
            FailureMode failureMode, boolean enabled
    ) {
        return jdbc.queryForObject("""
                INSERT INTO policies (
                    id, tenant_id, route_id, algorithm, capacity, refill_per_second,
                    window_ms, limit_count, failure_mode, version, enabled
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
                RETURNING id, tenant_id, route_id, algorithm, capacity, refill_per_second,
                          window_ms, limit_count, failure_mode, version, enabled
                """, this::mapPolicy,
                id, tenantId, routeId, algorithm.name(), capacity, refillPerSecond,
                windowMs, limitCount, failureMode.name(), enabled);
    }

    public Optional<PolicyRule> updatePolicy(
            UUID id, String routeId, Algorithm algorithm,
            Integer capacity, BigDecimal refillPerSecond, Long windowMs, Integer limitCount,
            FailureMode failureMode, boolean enabled
    ) {
        return jdbc.query("""
                UPDATE policies
                   SET route_id = ?,
                       algorithm = ?,
                       capacity = ?,
                       refill_per_second = ?,
                       window_ms = ?,
                       limit_count = ?,
                       failure_mode = ?,
                       enabled = ?,
                       version = version + 1
                 WHERE id = ?
                RETURNING id, tenant_id, route_id, algorithm, capacity, refill_per_second,
                          window_ms, limit_count, failure_mode, version, enabled
                """, this::mapPolicy,
                routeId, algorithm.name(), capacity, refillPerSecond,
                windowMs, limitCount, failureMode.name(), enabled, id).stream().findFirst();
    }

    public Optional<PolicyRule> disablePolicy(UUID id) {
        return jdbc.query("""
                UPDATE policies
                   SET enabled = FALSE,
                       version = version + 1
                 WHERE id = ?
                RETURNING id, tenant_id, route_id, algorithm, capacity, refill_per_second,
                          window_ms, limit_count, failure_mode, version, enabled
                """, this::mapPolicy, id).stream().findFirst();
    }

    public Optional<PolicyRule> findPolicy(UUID id) {
        return jdbc.query("""
                SELECT id, tenant_id, route_id, algorithm, capacity, refill_per_second,
                       window_ms, limit_count, failure_mode, version, enabled
                  FROM policies WHERE id = ?
                """, this::mapPolicy, id).stream().findFirst();
    }

    public List<PolicyRule> listPolicies(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            return jdbc.query("""
                    SELECT id, tenant_id, route_id, algorithm, capacity, refill_per_second,
                           window_ms, limit_count, failure_mode, version, enabled
                      FROM policies ORDER BY tenant_id, id
                    """, this::mapPolicy);
        }
        return jdbc.query("""
                SELECT id, tenant_id, route_id, algorithm, capacity, refill_per_second,
                       window_ms, limit_count, failure_mode, version, enabled
                  FROM policies WHERE tenant_id = ? ORDER BY id
                """, this::mapPolicy, tenantId);
    }

    public Optional<TenantSnapshot> loadSnapshot(String tenantId) {
        return findTenant(tenantId).map(t -> new TenantSnapshot(
                t.id(), t.name(), t.enabled(), t.snapshotVersion(), listPolicies(t.id())));
    }

    private TenantRecord mapTenant(ResultSet rs, int rowNum) throws SQLException {
        return new TenantRecord(
                rs.getString("id"),
                rs.getString("name"),
                rs.getBoolean("enabled"),
                rs.getLong("snapshot_version")
        );
    }

    private ApiKeyEntry mapApiKey(ResultSet rs, int rowNum) throws SQLException {
        return new ApiKeyEntry(
                rs.getString("key_hash"),
                rs.getString("tenant_id"),
                rs.getBoolean("enabled"),
                rs.getLong("version")
        );
    }

    private PolicyRule mapPolicy(ResultSet rs, int rowNum) throws SQLException {
        int cap = rs.getInt("capacity");
        Integer capacity = rs.wasNull() ? null : cap;
        long win = rs.getLong("window_ms");
        Long windowMs = rs.wasNull() ? null : win;
        int lim = rs.getInt("limit_count");
        Integer limitCount = rs.wasNull() ? null : lim;
        return new PolicyRule(
                rs.getObject("id", UUID.class),
                rs.getString("tenant_id"),
                rs.getString("route_id"),
                Algorithm.valueOf(rs.getString("algorithm")),
                capacity,
                rs.getBigDecimal("refill_per_second"),
                windowMs,
                limitCount,
                FailureMode.valueOf(rs.getString("failure_mode")),
                rs.getLong("version"),
                rs.getBoolean("enabled")
        );
    }

    public record TenantRecord(String id, String name, boolean enabled, long snapshotVersion) {
    }
}
