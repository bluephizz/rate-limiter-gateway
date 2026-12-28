# Interview Notes

## 1. Token Bucket vs. Sliding Window Log

| Aspect | Token Bucket | Sliding Window Log |
|---|---|---|
| State in Redis | Hash `{tokens, lastRefillMicros}` | Sorted set of request timestamps |
| Memory per key | `O(1)` | `O(limit)` (capped at 10,000 here) |
| Burst handling | Allows bursts up to `capacity`, then steady `refillPerSecond` | Exact cap of `limit` requests in any rolling `windowMs` |
| Boundary spikes | Can burst immediately after full refill | Eliminates fixed-window boundary doubling |
| Best for | APIs that tolerate short bursts and need tiny memory footprint | Strict quotas where exceeding `N` in any rolling window is unacceptable |

## 2. Why Lua?

- Redis executes a Lua script **atomically** on a single thread — no interleaving between `GET`/`ZCOUNT` and `SET`/`ZADD` across concurrent gateway replicas.
- Enables a **two-pass multi-tier check** in a single round-trip: if a tenant+route rule rejects the request, neither the tenant rule nor the IP rule is decremented.
- Uses `redis.call('TIME')` so all replicas share Redis's clock rather than relying on host clock synchronization.

## 3. Fail-Open vs. Fail-Closed

- **Fail-open** (global default here): prioritizes availability. Requests proceed with `X-RateLimit-Status: degraded`, limits are **not** enforced during the outage, and `ratelimiter_bypassed_total` counts bypassed traffic.
- **Fail-closed** (per-policy override; wins on disagreement): prioritizes safety/cost protection. Returns `503 Service Unavailable` with `Retry-After` and `application/problem+json`.
- **Uncached API key + Redis down**: always `503`, because identity cannot be verified without Redis.
- A **circuit breaker** avoids paying the 50ms timeout penalty on every request during a sustained outage and probes recovery in `HALF_OPEN`.

## 4. What Breaks on Redis Cluster?

- This implementation's combined script reads/writes multiple keys in one `EVAL`: e.g., `rl:{tenantId}:ip:<ip>`, `rl:{tenantId}:{ruleId}:{ver}`, and `rl:ip:<ip>`.
- On Redis Cluster, multi-key commands and Lua scripts fail with `CROSSSLOT Keys in request don't hash to the same slot` unless every key shares the same hash tag (e.g., `{tenantId}`).
- Even with hash tags on `tenantId`, cross-tenant/global IP keys (`rl:ip:<ip>`) cannot share a slot with every tenant. Moving to Redis Cluster requires either splitting global IP limits into a separate call or sharding keys with consistent `{tenantId}` hash tags (and accepting that hot tenants pin to one shard).
- Pub/Sub in Redis Cluster broadcasts to all nodes, which still works, though Redis 7+ sharded Pub/Sub changes the subscription model.

## 5. How to Handle a Hot Tenant

- **Short-term local fast-path / batching:** Maintain a small local token reserve per gateway replica (lease N tokens from Redis per round-trip instead of 1) to cut Redis QPS by ~Nx at the cost of slight over-allowance bounded by `replicas × batchSize`.
- **Local deny cache:** If a tenant's limit is already exhausted until `retryAfterMs`, short-circuit denials locally for a brief bounded duration before hitting Redis again.
- **Shard the counter:** Split a hot tenant's key across `K` sub-keys (`rl:{tenantId}:shard:{0..K-1}:...`) with `limit / K` per shard and round-robin or consistent hashing — trades minor fairness/strictness for horizontal Redis Cluster throughput.
- **Pre-auth shedding:** Keep invalid-key floods off Redis key lookups with the pre-auth IP limit and bounded negative cache.
