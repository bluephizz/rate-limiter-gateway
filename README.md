# Distributed Rate Limiter & API Gateway

A Spring Cloud Gateway (WebFlux) API gateway that enforces per-tenant, per-route, and IP rate limits globally across multiple replicas using atomic Redis Lua scripts, with predictable fail-open / fail-closed behaviour when Redis fails.

> Spring Cloud Gateway ships a built-in Redis rate limiter (`RequestRateLimiter`). This project writes its own to support **two algorithms** (token bucket and sliding window log), **atomic multi-tier checks** in a single Lua evaluation, and explicit **fail-open / fail-closed** semantics. See [ADR 002](docs/adr/002-custom-limiter.md).

## Architecture

```text
                       +--> gateway-1 (WebFlux + Caffeine + R4j) --+
client --> nginx:8080 -+                                           +--> mock-backend:8081
                       +--> gateway-2 (WebFlux + Caffeine + R4j) --+
                                  |                  ^
                             Lua / GET          Pub/Sub (rl:config:changed)
                                  v                  |
                              redis:7.4 <---- admin-api:8082 ----> postgres:16
                                               (not via nginx)

prometheus:9090 scrapes gateway-{1,2}:8080/actuator/prometheus --> grafana:3000
```

## One-Command Start

```bash
./mvnw clean package -DskipTests
docker compose -f infra/compose.yaml up --build -d --wait
```

Optional host port overrides (useful if `8080` is already in use): `GATEWAY_PORT`, `ADMIN_PORT`, `PROMETHEUS_PORT`, `GRAFANA_PORT`.

- Gateway (via nginx): `http://localhost:8080`
- Admin API (direct only, never via nginx): `http://localhost:8082`
- Prometheus: `http://localhost:9090`
- Grafana (file-provisioned dashboard `Rate Limiter Gateway`, default `admin` / `admin`): `http://localhost:3000`

## Demo Script

```bash
export ADMIN_API_KEY="dev-admin-key-change-me"

# 1. Create tenant
curl -sf -X POST http://localhost:8082/admin/v1/tenants \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_API_KEY" \
  -d '{"id":"acme","name":"Acme Corp","enabled":true}'

# 2. Issue API key (raw key is returned ONCE; only SHA-256 hash is stored)
API_KEY=$(curl -sf -X POST http://localhost:8082/admin/v1/api-keys \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_API_KEY" \
  -d '{"tenantId":"acme"}' | python3 -c "import sys,json; print(json.load(sys.stdin)['apiKey'])")

# 3. Create policy on orders route (sliding window: 5 req / 60s)
curl -sf -X POST http://localhost:8082/admin/v1/policies \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_API_KEY" \
  -d '{"tenantId":"acme","routeId":"orders","algorithm":"SLIDING_WINDOW_LOG","windowMs":60000,"limitCount":5,"failureMode":"FAIL_OPEN"}'

# 4. Call gateway 6 times (first 5 return 200, 6th returns 429 with Retry-After)
for i in 1 2 3 4 5 6; do
  curl -s -o /dev/null -w "req $i -> HTTP %{http_code}\n" -H "X-API-Key: $API_KEY" http://localhost:8080/api/v1/orders
done
```

## Algorithm Comparison

| Algorithm | Redis Structure | Memory | Burst Behaviour | TTL |
|---|---|---|---|---|
| **Token Bucket** | Hash `{tokens, lastRefillMicros}` | `O(1)` | Allows bursts up to `capacity`, refills at `refillPerSecond` | ~2× full refill time |
| **Sliding Window Log** | Sorted set of timestamps | `O(limit)` (capped at `10,000`) | Strict rolling `limit` in `windowMs`; rejected calls not recorded | `windowMs` |

Both run inside a single two-pass Lua script (`gateway/src/main/resources/lua/rate_limit.lua`) using `redis.call('TIME')`. If any tier denies, nothing is consumed from the other tiers.

## Failure Modes

| Scenario | Behaviour | HTTP Status | Headers |
|---|---|---|---|
| Allowed | Proxied to backend | Backend status | `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset` |
| Rate limited | Denied | `429` | Above + `Retry-After` (`ceil(retryAfterMs/1000)`) |
| Redis down, `FAIL_OPEN` (default) | Limits bypassed, counted in `ratelimiter_bypassed_total` | Backend status | `X-RateLimit-Status: degraded` |
| Redis down, `FAIL_CLOSED` (wins on disagreement) | Denied | `503` | `Retry-After` (default `5s`), `application/problem+json` |
| Redis down, API key not in local cache | Identity cannot be verified | `503` | `Retry-After` (default `5s`), `application/problem+json` |
| Missing / invalid / revoked API key | Rejected | `401` | `application/problem+json` |

## Benchmarks

Reproduce with (pinned `grafana/k6:0.55.2`):

```bash
GATEWAY_PORT=18080 ./benchmarks/run-benchmarks.sh
```

> **Note:** The k6 load generator container shares the host machine with all services under test. Subtracting percentiles (`through-gateway - baseline`) is an estimate only.

**Environment** ([raw](benchmarks/results/environment.txt)): AMD Ryzen 7 6800H (16 threads), 14 GiB RAM, Linux 7.3.9, Java `21.0.13.1`, Docker `29.10.2`, Compose `5.8.1`, `grafana/k6:0.55.2`.

### Fixed arrival rate: 200 req/s for 15s (0ms mock latency, 3 runs each)

| Test | Run 1 p50 / p95 / p99 | Run 2 p50 / p95 / p99 | Run 3 p50 / p95 / p99 | **Median** p50 / p95 / p99 |
|---|---|---|---|---|
| `baseline` (direct backend) | 0.952 / 1.77 / 2.54 ms | 0.610 / 0.930 / 1.11 ms | 0.365 / 0.587 / 0.747 ms | **0.610 / 0.930 / 1.11 ms** |
| `through-gateway` (nginx + 2 gw + Redis Lua) | 2.78 / 4.83 / 5.75 ms | 2.24 / 2.97 / 3.57 ms | 1.82 / 2.28 / 2.69 ms | **2.24 / 2.97 / 3.57 ms** |
| Estimated added overhead | — | — | — | **~1.63 / ~2.04 / ~2.46 ms** (target: p99 < 5 ms) |

Raw outputs: [baseline](benchmarks/results/baseline-run1.txt) · [through-gateway](benchmarks/results/through-gateway-run1.txt).

Gateway's own limiter latency histogram (Prometheus `ratelimiter_check_duration_seconds_bucket`):
- **p50:** `0.524 ms` ([raw](benchmarks/results/prom-limiter-p50.json))
- **p95:** `0.879 ms` ([raw](benchmarks/results/prom-limiter-p95.json))
- **p99:** `1.171 ms` ([raw](benchmarks/results/prom-limiter-p99.json))

### Functional & chaos runs

| Test | Result | Raw |
|---|---|---|
| `over-limit` (limit 100, 100 req/s × 10s) | `100` × `200`, `900` × `429` | [over-limit.txt](benchmarks/results/over-limit.txt) |
| `burst` (capacity 50, 50 VUs × 6) | `50` × `200`, `250` × `429` | [burst.txt](benchmarks/results/burst.txt) |
| `chaos` (50 req/s × 20s, Redis stopped 6s mid-run, `FAIL_OPEN`) | `1001/1001` × `200`, `516` degraded, p99 `3.90 ms`, max `8.88 ms` | [chaos.txt](benchmarks/results/chaos.txt) |

## Verification

```bash
./mvnw clean verify
```

## Limitations

- **Single-node Redis only:** Redis Cluster is out of scope; the combined multi-tier Lua script would hit `CROSSSLOT` errors without hash-tag redesign (see [docs/interview-notes.md](docs/interview-notes.md)).
- **Redis restart resets limiter state:** Counters reset if Redis restarts empty; policy snapshots are repaired by the scheduled `admin-api` reconciliation job.
- **No dynamic tenant-level billing or UI:** Out of scope by design.
- **Shared-host benchmarks:** Latency measurements include Docker bridge and CPU contention with the load generator.

## Documentation

- ADRs: [001](docs/adr/001-clarifications.md) · [002](docs/adr/002-custom-limiter.md) · [003](docs/adr/003-single-multi-tier-script.md) · [004](docs/adr/004-snapshot-distribution.md) · [005](docs/adr/005-failure-defaults.md)
- Interview notes: [docs/interview-notes.md](docs/interview-notes.md)
