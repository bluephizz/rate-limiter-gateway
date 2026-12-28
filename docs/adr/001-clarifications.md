# ADR 001: Contract Clarifications

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

The initial roadmap (`rate-limiter-gateway-roadmap.md`) left several contract details ambiguous across Sections 3 through 6. These decisions amend and clarify the roadmap.

## Decisions

1. **Pre-authentication IP limit:**
   - Configured via static properties.
   - Runs as its own Redis Lua call using key `rl:ip:<ip>`.
   - Runs **before** the API key lookup for any key not already cached as valid, so floods of random keys cannot hammer Redis key lookups.
   - Exceeding this limit returns `429` (with rate-limit headers and `Retry-After`) before key verification.

2. **Authenticated IP rule:**
   - Optional static property.
   - Uses key `rl:{tenantId}:ip:<ip>`.
   - Evaluated inside the single combined Lua call alongside tenant and tenant+route rules.

3. **Versioning and tombstones:**
   - Add `tenants.snapshot_version bigint not null default 1`, incremented in the same database transaction as any tenant or policy change.
   - Add `api_keys.version bigint not null default 1`, incremented on any key state change.
   - Delete operations perform a soft delete (`enabled = false`) and bump the version so tombstones can be republished during reconciliation.
   - Writing a tenant snapshot or key entry to Redis must **atomically reject** older versions (using a Lua script comparing the incoming version against the stored version).

4. **Rate-limit headers and rule selection:**
   - `X-RateLimit-Reset` = `ceil(resetMs / 1000)` (whole seconds, rounded up; `0` when idle/full).
   - Token bucket `resetMs` = time until the bucket refills to `capacity`.
   - Sliding window log `resetMs` = time until the oldest recorded request in the window expires (`0` when empty).
   - Most restrictive rule when **allowed**: lowest `remaining`, tie-broken by longest `resetMs`.
   - When **denied**: report the denying rule with the largest `retryAfterMs`.
   - `Retry-After` on `429` = `ceil(retryAfterMs / 1000)` (at least 1).

5. **503 `Retry-After`:**
   - Configurable property, default `5` seconds.

6. **Admin API authentication:**
   - Header: `X-Admin-Key`.
   - Environment variable: `ADMIN_API_KEY`.
   - Compared using constant-time byte comparison (`MessageDigest.isEqual`).
   - Application fails startup if `ADMIN_API_KEY` is unset or blank.

7. **Routes:**
   - Route IDs: `orders` (`/api/v1/orders/**`) and `search` (`/api/v1/search/**`).
   - `policies.route_id IS NULL` means a tenant-wide rule.

8. **Tooling and benchmarking:**
   - Initialize git if not already initialized.
   - Use a pinned `grafana/k6` Docker image for Phase 6 load tests, and explicitly note in the benchmark results that the load generator shares the machine with the services under test.

9. **Redis down with fail-open on pre-auth IP check:**
   - Skip the pre-auth IP check, add `X-RateLimit-Status: degraded`, and continue to API key verification.
   - A key not already in the local cache still returns `503` (identity cannot be verified).
