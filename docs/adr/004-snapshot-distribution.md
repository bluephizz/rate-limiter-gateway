# ADR 004: Versioned Snapshot Distribution via Redis and Caffeine

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

Gateways must stay decoupled from PostgreSQL so database outages never disrupt traffic, while policy changes and key revocations propagate quickly across replicas.

## Decision

- `admin-api` is the only service talking to PostgreSQL (Flyway schema).
- After commit, `admin-api` writes versioned JSON snapshots to Redis (`rl:config:tenant:{id}` and `rl:config:key:{hash}`) using an atomic Lua version check (`put_versioned.lua` rejects strictly older versions) and publishes on `rl:config:changed`.
- A scheduled job republishes all tenants and keys from PostgreSQL to repair failed publishes or a flushed Redis.
- Gateways keep positive entries (and soft-delete tombstones) in Caffeine with `refreshAfterWrite(30s)` and **no** `expireAfterWrite`, so known tenants keep their rules during outages.
- Pub/Sub triggers an async **refresh**, never an eviction. Unknown keys use a separate bounded negative cache (`expireAfterWrite(10s)`, `maximumSize(10_000)`).

## Consequences

- PostgreSQL downtime has zero impact on data-plane traffic.
- Dropped Pub/Sub messages self-heal within one `refreshAfterWrite` cycle.
- Older snapshots cannot resurrect a revoked API key or overwrite newer policies.
