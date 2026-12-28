# Roadmap: Distributed Rate Limiter & API Gateway

Build specification for an AI coding agent. Work through the phases in order.

## 0. Agent operating rules

1. Read this whole file before writing code. Sections 2 to 6 are contracts.
2. Do one phase at a time. A phase is done only when every item under **Done when** passes by running it.
3. Commit after each passing task, with a message naming the phase (`P2: add token bucket`).
4. Keep `PROGRESS.md`: current phase, finished tasks, commands run, open problems. Read it first when resuming.
5. Write the failing test first for limiter logic.
6. Never weaken, skip or delete a test to make a phase pass.
7. Never write a benchmark number you did not measure. Save raw output in `benchmarks/results/`.
8. Record any departure from this spec in `docs/adr/NNN-title.md`.
9. Check official docs before using an API you are unsure of. Older gateway examples use outdated artifact and property names.
10. Never block a Netty event-loop thread.

**Stop and ask the human before:** changing a contract in sections 3 to 6, adding infrastructure, spending money, pushing to a remote, or continuing after a test still fails following three distinct fix attempts.

## 1. Goal and scope

A gateway that enforces per-tenant and per-route limits correctly across several replicas, and behaves predictably when Redis fails.

**In scope:** API key identification, two algorithms, multi-tier limits, live policy updates, fail-open and fail-closed, observability, load and chaos tests.

**Out of scope:** billing, UI, Redis Cluster, multi-region, service discovery.

## 2. Stack

| Item | Choice |
|---|---|
| Java | 21 (LTS) |
| Framework | Spring Boot 3.5.x, Spring Cloud 2025.0.x |
| Gateway | `spring-cloud-starter-gateway-server-webflux` |
| Resilience | `spring-cloud-starter-circuitbreaker-reactor-resilience4j` (version from the Spring Cloud BOM) |
| State | Redis (current stable) + Lua, reactive client |
| Local cache | Caffeine |
| Policies | PostgreSQL 16 or newer, Flyway |
| Admin API | Spring MVC |
| Tests | JUnit, AssertJ, Testcontainers, Awaitility, `WebTestClient` |
| Load | k6 |
| Observability | Actuator, Micrometer, Prometheus, Grafana |
| Runtime | Docker Compose, nginx in front of two gateway replicas |

Verify artifact names and pin patch versions in Phase 0. Configuration lives under `spring.cloud.gateway.server.webflux.*`.

Spring Cloud Gateway ships a Redis rate limiter. This project writes its own to support two algorithms, atomic multi-tier checks and failure modes. Say so in the README.

### Modules

```text
common/        policy model, snapshot format
gateway/       filters, limiter, Lua scripts, cache
admin-api/     policy CRUD and publishing
mock-backend/  /api/v1/orders, /api/v1/search, configurable latency
load-tests/    k6 scripts
infra/         compose.yaml, nginx, Prometheus, Grafana
docs/adr/
```

## 3. Request pipeline

1. Read `X-API-Key`. Missing or unknown → `401`. Store and compare only SHA-256 hashes.
2. Resolve tenant and match route.
3. Collect applicable rules: client IP, tenant, tenant+route.
4. Evaluate all rules in **one** Lua call. Consume from all only if all allow.
5. Allowed: add headers, proxy. Denied: `429`.
6. Remove client-supplied `X-Tenant-Id` and set the trusted value before proxying. Do not forward the API key.

Client IP: use `X-Forwarded-For` only from trusted proxies (`spring.cloud.gateway.server.webflux.trusted-proxies`). Test that a spoofed header cannot evade a limit. A pre-authentication IP limit must also protect against floods of invalid keys.

### Responses

| Case | Status | Headers |
|---|---|---|
| Allowed | backend status | `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset` |
| Limited | 429 | the above + `Retry-After` (whole seconds, rounded up) |
| Redis down, fail-open | backend status | `X-RateLimit-Status: degraded` |
| Redis down, fail-closed | 503 | `Retry-After` |

Headers report the most restrictive rule. `Reset` is seconds from now. Errors use `application/problem+json`.

## 4. Algorithms

Each rule picks one. Scripts use `redis.call('TIME')` so replica clock skew does not matter.

**Token bucket:** hash `{tokens, lastRefillMicros}`; parameters `capacity`, `refillPerSecond`; refill by elapsed time, capped at capacity; TTL about twice the full-refill time.

**Sliding window log:** sorted set of request timestamps; parameters `limit`, `windowMs`; `ZREMRANGEBYSCORE`, `ZCARD`, then `ZADD` with a unique member; TTL = window. Rejected requests are not recorded. Memory grows with the limit, so cap `limit` at 10,000.

**Combined script:** first pass computes every rule's decision without consuming; second pass commits only if all passed. Returns `{allowed, limit, remaining, resetMs, retryAfterMs, deniedRule}`.

Keys: `rl:{tenantId}:{ruleId}:{ruleVersion}`. IP rules before authentication: `rl:ip:<ip>`.

## 5. Policies

### PostgreSQL

```sql
tenants(id text primary key, name text, enabled boolean)
api_keys(key_hash text primary key, tenant_id text references tenants, enabled boolean)
policies(id uuid primary key, tenant_id text, route_id text null,
         algorithm text, capacity int, refill_per_second numeric,
         window_ms bigint, limit_count int,
         failure_mode text, version bigint, enabled boolean)
```

Add `CHECK` constraints so each algorithm has its required positive parameters.

### Admin API

CRUD under `/admin/v1/tenants`, `/admin/v1/api-keys`, `/admin/v1/policies`, protected by an admin credential from the environment. A new API key is shown once. The admin port is not exposed through nginx.

### Distribution

- After commit, the admin API writes a versioned snapshot per tenant to Redis (`rl:config:tenant:{id}`, key lookup `rl:config:key:{hash}`) and publishes on `rl:config:changed`.
- A scheduled admin job republishes from PostgreSQL, repairing a failed publish or a flushed Redis.
- Gateways never query PostgreSQL. They load into Caffeine with `refreshAfterWrite` (30s) and **no** `expireAfterWrite`, so known tenants keep their rules during an outage.
- A Pub/Sub message triggers a refresh, not an eviction. Pub/Sub can drop messages, so periodic refresh is the safety net.
- Ignore snapshots older than the cached version. Cache unknown keys briefly, with a size bound.
- A disabled or deleted key or tenant publishes a tombstone that replaces the cached entry.

## 6. Failure behaviour

- Redis command timeout: 50 ms (configurable).
- Resilience4j circuit breaker around the limiter call, with open, half-open and closed transitions.
- Global default `fail-open`; per-policy override. If applicable rules disagree, `fail-closed` wins.
- Key not in cache and Redis unreachable: `503`, since identity cannot be verified.
- Fail-open means limits are **not** enforced. Log transitions and count bypassed requests.
- After Redis restarts empty, limiter state resets. Document this.

## 7. Phases

### Phase 0: Skeleton
- Modules, wrapper, `compose.yaml`, mock backend, gateway routing through nginx, CI running `./mvnw verify`, `README`, `PROGRESS.md` (keep the provided `AGENTS.md`).

**Done when:** a request travels nginx → gateway → backend on both replicas.

### Phase 1: Identity and static limits
- API key filter, route matching, problem responses, `RateLimiter` interface, policies from YAML.

**Done when:** 401 and header-sanitising tests pass.

### Phase 2: Lua limiters
- Token bucket, sliding log, combined script, reactive execution, response headers.

**Done when:** against real Redis, 500 concurrent requests on a limit of 100 allow exactly 100 (sliding log with a long window; token bucket with negligible refill); a request denied by one tier consumes nothing from others; refill and window boundaries are tested; two gateway instances together allow exactly the limit.

### Phase 3: Control plane
- Schema, admin API, publishing, Caffeine cache, Pub/Sub, reconciliation. Replace YAML policies.

**Done when:** a policy change applies on both replicas within 2s without restart; with the message suppressed it applies within one refresh cycle; a revoked key stops working; PostgreSQL being down does not affect gateway traffic.

### Phase 4: Resilience
- Timeout, circuit breaker, both failure modes.

**Done when:** tests stop Redis mid-traffic in each mode, see the documented responses, and see enforcement resume after restart. The gateway never crashes or hangs.

### Phase 5: Observability
- Metrics: decisions by outcome, route and algorithm; limiter latency histogram; breaker state; bypassed requests; cache hit rate.
- Keep labels bounded. Never label by API key or IP. Provision a Grafana dashboard from files.

**Done when:** the dashboard works on a fresh start.

### Phase 6: Load and chaos
- k6: `baseline` (backend directly), `through-gateway` (high limits), `over-limit`, `burst`, `chaos` (kill Redis mid-run).
- Gateway overhead = difference between the first two at the same fixed arrival rate. Keep mock latency fixed for this comparison, run three times, report the median.
- Subtracting percentiles is only an estimate. Also record the gateway's own limiter latency.
- Target: added p99 under 5 ms. It is a target, not a claim. If missed, report the real value and profile.

**Done when:** README has results with hardware, versions, commands and raw output.

### Phase 7: Polish
- README: architecture diagram, one-command start, demo script, algorithm comparison, failure-mode table, limitations.

**Done when:** a clean clone runs using only the README.

## 8. Final acceptance checklist

- [ ] `./mvnw verify` green from a clean clone
- [ ] Limits hold globally across replicas
- [ ] Both failure modes demonstrated
- [ ] No plaintext API keys stored or logged; no secrets in the repo
- [ ] Benchmarks reproducible
- [ ] ADRs for: custom limiter, single multi-tier script, snapshot distribution, failure defaults
- [ ] `docs/interview-notes.md`: token bucket vs sliding log; why Lua; fail-open vs fail-closed; what breaks on Redis Cluster; how to handle a hot tenant
