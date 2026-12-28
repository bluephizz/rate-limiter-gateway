# Progress

## Current Phase
Phase 7: Polish (DONE — tagged `phase-7`)

## Review Fixes Gate (post-`phase-7`)
- `./mvnw clean verify -o` → `BUILD SUCCESS` (37 tests: `common` 3, `gateway` 27, `admin-api` 5, `mock-backend` 2; 0 failures/errors/skipped).
- Concurrency reruns (`RedisLuaRateLimiterIntegrationTest,CachingRedisPolicyStoreTest`) → **5/5 PASSED**.
- Live Postgres outage check (F4): `GATEWAY_PORT=18080 docker compose -f infra/compose.yaml up -d --wait`, stopped `rate-limiter-gateway-postgres-1`, sent 5 requests to `/api/v1/orders` → all 5 returned `HTTP 200`.
- Hygiene check: clean (no `@Disabled`, `TODO`, `FIXME`, or empty catch blocks). Existing tags (`phase-0`..`phase-7`) untouched.

## Phase 7 Gate Results
### Done when
- [x] `README.md` includes architecture diagram, custom-limiter rationale, one-command start, demo script, algorithm comparison, failure-mode table, real measured benchmark results with hardware/versions/raw output links, and limitations.
- [x] ADRs written: `001-clarifications.md`, `002-custom-limiter.md`, `003-single-multi-tier-script.md`, `004-snapshot-distribution.md`, `005-failure-defaults.md`.
- [x] `docs/interview-notes.md` covers token bucket vs sliding log, why Lua, fail-open vs fail-closed, Redis Cluster breakages, and hot tenant strategies.
- [x] Next: fresh-clone `./mvnw clean verify` verification.

## Phase 6 Gate Results
### Done when
- [x] k6 scripts created in `load-tests/`: `baseline.js`, `through-gateway.js`, `over-limit.js`, `burst.js`, `chaos.js`.
- [x] Reproducible benchmark runner created in `benchmarks/run-benchmarks.sh` (pinned `grafana/k6:0.55.2`).
- [x] `baseline` (3x) and `through-gateway` (3x) at 200 req/s, 15s, 0ms mock latency saved in `benchmarks/results/`:
  - Baseline median: p50 `0.610 ms`, p95 `0.930 ms`, p99 `1.11 ms`
  - Through-gateway median: p50 `2.24 ms`, p95 `2.97 ms`, p99 `3.57 ms`
  - Estimated added p99 (median difference): `~2.46 ms` (under 5 ms target; load generator shares the host machine)
- [x] Prometheus limiter latency histogram (`ratelimiter_check_duration_seconds`): p50 `0.524 ms`, p95 `0.879 ms`, p99 `1.171 ms`.
- [x] `over-limit`: 100 allowed (`200`), 900 limited (`429`).
- [x] `burst`: 50 allowed (`200`), 250 limited (`429`).
- [x] `chaos` (Redis stopped & restarted mid-run, fail-open): 1001/1001 `200`, 516 `X-RateLimit-Status: degraded`, max `8.88 ms`.

### Contracts touched
- Section 0 Rule 7: Never write a benchmark number you did not measure. Save raw output in `benchmarks/results/`.
- ADR 001: Pinned `grafana/k6` Docker image; note shared machine.

## Phase 5 Gate Results
### Done when
- [x] Gateway `/actuator/prometheus` exposes `ratelimiter_decisions_total`, `ratelimiter_check_duration_seconds` histogram, `ratelimiter_circuit_breaker_state`, `ratelimiter_bypassed_total`, and `ratelimiter_cache_hit_rate` with bounded labels (`RateLimiterMetricsTest`).
- [x] Fresh `docker compose -f infra/compose.yaml up --build -d --wait` (with `name: rate-limiter-gateway` and configurable host ports; tested with `GATEWAY_PORT=18080` due to unrelated container on `8080`) reports both `gateway-1:8080/actuator/prometheus` and `gateway-2:8080/actuator/prometheus` as `"health":"up"` in Prometheus.
- [x] Grafana `GET /api/dashboards/uid/rate-limiter-gateway` returns the file-provisioned dashboard `"Rate Limiter Gateway"` with all 5 panels.
- [x] `./mvnw clean verify -o` — `BUILD SUCCESS` (30.340 s, 30 tests run, 0 failures/errors/skipped).

### Fixes made during Phase 5 verification
- Added explicit `name: rate-limiter-gateway` to `infra/compose.yaml` to avoid colliding with unrelated `infra-*` containers.
- Separated Lettuce `connect-timeout: 2s` (for DNS/TCP/HELLO on startup) from the strict reactive `50ms` per-command timeout in `ResilientRateLimiter` and `CachingRedisPolicyStore`.

### Contracts touched
- Section 2 (Observability: Actuator, Micrometer, Prometheus, Grafana).
- Phase 5 (bounded labels, never API key or IP, file-provisioned Grafana dashboard).

## Phase 4 Gate Results
### Done when
- [x] Pausing Redis mid-traffic with `FAIL_OPEN` returns `200` with `X-RateLimit-Status: degraded` and never crashes or hangs (`ResilienceIntegrationTest`).
- [x] Pausing Redis mid-traffic with `FAIL_CLOSED` (and `FAIL_OPEN` + `FAIL_CLOSED` disagreement → `FAIL_CLOSED` wins) returns `503` with `Retry-After: 5` and `application/problem+json` (`ResilienceIntegrationTest`).
- [x] Uncached key while Redis is unreachable returns `503` with `Retry-After: 5` and `application/problem+json` (`ResilienceIntegrationTest`).
- [x] Pre-auth IP check with `FAIL_OPEN` skips check, sets `X-RateLimit-Status: degraded`, and continues to key verification.
- [x] Circuit breaker transitions `CLOSED` → `OPEN` → `HALF_OPEN` → `CLOSED`, and enforcement resumes after Redis unpauses (`ResilienceIntegrationTest`).
- [x] `./mvnw clean verify` — `BUILD SUCCESS` (30.367 s, 29 tests run, 0 failures/errors/skipped).

### Contracts touched
- Section 3 (Responses): `X-RateLimit-Status: degraded`, `503` + `Retry-After` + `application/problem+json`.
- Section 6 (Failure behaviour): 50ms configurable Redis timeout, Resilience4j circuit breaker, global default `fail-open`, `fail-closed` wins on disagreement, uncached key + Redis down → `503`, count bypassed requests and log transitions.
- ADR 001: configurable 503 `Retry-After` (default 5s), fail-open pre-auth IP check behavior.

## Phase 3 Gate Results
### Done when
- [x] Policy change via Pub/Sub `rl:config:changed` applies on both replicas within 2s (`pubSubRefreshesBothReplicasWithin2Seconds`).
- [x] With Pub/Sub suppressed, policy change applies within one `refreshAfterWrite` cycle (`withoutPubSubChangeAppliesWithinRefreshCycle`).
- [x] Revoked key tombstone replaces cached entry and ignores older versions (`revokedKeyTombstoneReplacesCachedEntryAndIgnoresOlderVersion`).
- [x] Gateways never query PostgreSQL (no Postgres driver/dependency in `gateway/pom.xml`).
- [x] Admin API fails startup if `ADMIN_API_KEY` is blank, returns 401 on missing/wrong `X-Admin-Key`, stores only SHA-256 hash, atomically rejects older Redis snapshots via `put_versioned.lua` (`AdminApiContextTest`, 3/3 passed on real Postgres 16 + Redis 7.4).
- [x] `./mvnw clean verify` — `BUILD SUCCESS` (1m28s, 28 tests run, 0 failures/errors/skipped).

### Contracts touched
- Section 5 (PostgreSQL schema, CHECK constraints, Admin API paths/auth, Redis keys `rl:config:tenant:{id}`, `rl:config:key:{hash}`, Pub/Sub `rl:config:changed`, Caffeine `refreshAfterWrite` 30s and NO `expireAfterWrite`, tombstones, reconciliation).
- ADR 001: `tenants.snapshot_version`, `api_keys.version`, soft-delete tombstones, atomic Lua version guard, `X-Admin-Key` / `ADMIN_API_KEY` constant-time check & fail-fast startup.

## Phase 2 Gate Results
### Done when
- [x] Against real Redis (Testcontainers `redis:7.4-alpine`), 500 concurrent requests on a limit of 100 allow exactly 100 for sliding window log (long window) and token bucket (negligible refill).
- [x] A request denied by one tier consumes nothing from other tiers (`deniedByOneTierConsumesNothingFromOtherTiers`).
- [x] Token bucket refill and sliding window boundaries are tested (`tokenBucketRefillsOverTime`, `slidingWindowExpiresOldEntriesAtWindowBoundary`).
- [x] Two gateway limiter instances sharing Redis together allow exactly 100 out of 500 concurrent (`twoInstancesTogetherAllowExactly100OutOf500Concurrent`).
- [x] Concurrency tests pass 5 runs in a row (`RedisLuaRateLimiterIntegrationTest` run 5/5 PASSED).
- [x] `./mvnw clean verify -o` — `BUILD SUCCESS` (17.468 s, 22 tests run, 0 failures/errors/skipped).

### Contracts touched
- Section 3 (Responses): `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`, `Retry-After`.
- Section 4 (Algorithms): `redis.call('TIME')`, token bucket hash `{tokens, lastRefillMicros}` + TTL ~2x full refill, sliding window log sorted set + `ZREMRANGEBYSCORE`/`ZCARD`/`ZADD` + TTL = window + cap 10,000, combined two-pass script returning `{allowed, limit, remaining, resetMs, retryAfterMs, deniedRule}`.
- ADR 001: `resetMs` definitions, most restrictive tie-break, worst `retryAfterMs` on denial.

## Phase 1 Gate Results
### Done when
- [x] 401 tests pass (`RateLimitFilterIntegrationTest`: missing key, unknown key, disabled key return `401` `application/problem+json`).
- [x] Header-sanitising tests pass (`validKeySanitizesHeadersAndAddsRateLimitHeaders`: replaces spoofed `X-Tenant-Id`, strips `X-API-Key`, sets `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`).
- [x] Spoofed `X-Forwarded-For` tests pass (`ClientIpResolverTest`: 3/3 passed).
- [x] Pre-auth IP limit flood test passes (`preAuthIpLimitBlocksInvalidKeyFloodBefore401`: returns `429` with `Retry-After` and `application/problem+json`).
- [x] `./mvnw clean verify -o` — `BUILD SUCCESS` (16.592 s, 15 tests run, 0 failures/errors/skipped).

### Contracts touched
- Section 3 (Request pipeline & Responses): `X-API-Key` SHA-256 hashing, `401`, `429`, `application/problem+json`, `X-Tenant-Id` sanitisation, strip `X-API-Key`, trusted-proxies `X-Forwarded-For`, rate-limit headers.
- Section 4 (Algorithms & keys): `rl:{tenantId}:{ruleId}:{ruleVersion}`, `rl:ip:<ip>`.
- ADR 001: pre-auth IP check before uncached key lookup, optional `rl:{tenantId}:ip:<ip>`, header rounding, route IDs `orders` / `search`.

## Phase 0 Gate Results
### Done when
- [x] A request travels nginx → gateway → backend on both replicas — `docker compose -f infra/compose.yaml up --build -d --wait` and 6 requests to `http://localhost:8080/api/v1/orders` returned `200 OK` alternating `X-Gateway-Instance: gateway-1` and `X-Gateway-Instance: gateway-2`.
- [x] `./mvnw clean verify` — `BUILD SUCCESS` in 29.700 s (`rate-limiter-gateway`, `common`, `gateway`, `admin-api`, `mock-backend`).

### Contracts touched
- Section 2 (Stack & Modules): Java 21, Spring Boot 3.5.16, Spring Cloud 2025.0.3, `spring-cloud-starter-gateway-server-webflux`, `spring.cloud.gateway.server.webflux.*`.
- ADR 001: Route IDs `orders` (`/api/v1/orders/**`) and `search` (`/api/v1/search/**`).

## Completed Tasks
- Initialized git repository on `main`.
- Recorded approved clarifications in `docs/adr/001-clarifications.md`.
- Generated Maven Wrapper (`./mvnw`, Maven 3.9.9, wrapper 3.4.0).
- Created multi-module skeleton (`common`, `gateway`, `admin-api`, `mock-backend`, `infra`, `load-tests`, `.github/workflows/ci.yml`, `README.md`).

## Commands Run
- `./mvnw clean verify` → `BUILD SUCCESS` (29.7s)
- `docker compose -f infra/compose.yaml up --build -d --wait` + 6 curls to `http://localhost:8080/api/v1/orders` → 3x `gateway-1`, 3x `gateway-2`, all `200 OK`

## Open Problems
- None.

## Later
- None yet.
