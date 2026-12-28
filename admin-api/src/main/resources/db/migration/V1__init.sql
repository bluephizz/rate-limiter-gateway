CREATE TABLE tenants (
    id               TEXT PRIMARY KEY,
    name             TEXT NOT NULL,
    enabled          BOOLEAN NOT NULL DEFAULT TRUE,
    snapshot_version BIGINT NOT NULL DEFAULT 1
);

CREATE TABLE api_keys (
    key_hash  TEXT PRIMARY KEY,
    tenant_id TEXT NOT NULL REFERENCES tenants (id),
    enabled   BOOLEAN NOT NULL DEFAULT TRUE,
    version   BIGINT NOT NULL DEFAULT 1
);

CREATE INDEX idx_api_keys_tenant_id ON api_keys (tenant_id);

CREATE TABLE policies (
    id                UUID PRIMARY KEY,
    tenant_id         TEXT NOT NULL REFERENCES tenants (id),
    route_id          TEXT NULL,
    algorithm         TEXT NOT NULL,
    capacity          INT NULL,
    refill_per_second NUMERIC NULL,
    window_ms         BIGINT NULL,
    limit_count       INT NULL,
    failure_mode      TEXT NOT NULL,
    version           BIGINT NOT NULL DEFAULT 1,
    enabled           BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT chk_policies_failure_mode CHECK (failure_mode IN ('FAIL_OPEN', 'FAIL_CLOSED')),
    CONSTRAINT chk_policies_algorithm_params CHECK (
        (algorithm = 'TOKEN_BUCKET' AND capacity IS NOT NULL AND capacity > 0
            AND refill_per_second IS NOT NULL AND refill_per_second > 0)
        OR
        (algorithm = 'SLIDING_WINDOW_LOG' AND window_ms IS NOT NULL AND window_ms > 0
            AND limit_count IS NOT NULL AND limit_count > 0 AND limit_count <= 10000)
    )
);

CREATE INDEX idx_policies_tenant_id ON policies (tenant_id);
