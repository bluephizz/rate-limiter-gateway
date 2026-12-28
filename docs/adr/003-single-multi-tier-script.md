# ADR 003: Single Atomic Two-Pass Multi-Tier Lua Script

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

A single authenticated request may match multiple rate-limit tiers simultaneously (authenticated IP rule, tenant-wide rule, tenant+route rule). Checking them in separate Redis round-trips introduces race conditions and partial consumption when a later tier denies a request.

## Decision

Evaluate all applicable rules for an authenticated request inside a single Redis Lua script (`rate_limit.lua`) using two passes:
1. **Pass 1 (evaluate):** Compute every rule's allow/deny decision, remaining count, `resetMs`, and `retryAfterMs` without mutating any Redis key.
2. **Pass 2 (commit):** Only if all rules allow, write the updated token bucket hashes / sliding window sorted sets and TTLs.

Time is read once per call via `redis.call('TIME')` so replica clock skew cannot affect enforcement.

## Consequences

- One network round-trip per request for all authenticated tiers.
- Zero phantom consumption when one tier rejects a request.
- Rejected sliding-window requests are not recorded in the sorted set.
- Multi-key scripts assume single-node Redis (cross-slot errors would occur on Redis Cluster without hash-tag co-location).
