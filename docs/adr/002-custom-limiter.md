# ADR 002: Custom Rate Limiter Instead of Spring Cloud Gateway Built-In

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

Spring Cloud Gateway ships `RequestRateLimiterGatewayFilterFactory` backed by a Redis token bucket Lua script.

## Decision

Implement a custom reactive `RateLimiter` (`RedisLuaRateLimiter`) with our own Lua scripts instead of using the built-in filter.

## Rationale

The built-in filter only supports a single token bucket per request and does not offer:
1. Two selectable algorithms (token bucket and sliding window log).
2. Atomic multi-tier evaluation (IP + tenant + tenant+route) in one Lua round-trip where a denial on one tier consumes nothing from the others.
3. Explicit per-policy `FAIL_OPEN` / `FAIL_CLOSED` failure semantics with `FAIL_CLOSED` winning on disagreement.
4. `redis.call('TIME')` clock uniformity and custom `X-RateLimit-*` / `X-RateLimit-Status: degraded` header contracts.
