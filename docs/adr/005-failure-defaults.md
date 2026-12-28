# ADR 005: Failure Defaults and Circuit Breaker Behaviour

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

Redis can become unreachable or slow during traffic. The gateway must never hang, crash, or silently make arbitrary choices.

## Decision

- Redis reactive command timeout defaults to `50ms` (configurable). Lettuce startup `connect-timeout` is separated at `2s` so container DNS/TCP/`HELLO` handshakes do not cause startup failures.
- A Resilience4j circuit breaker wraps the rate limiter call with `CLOSED`, `HALF_OPEN`, and `OPEN` transitions. Transitions are logged and exposed via Micrometer.
- Global default failure mode is `FAIL_OPEN`. Individual policies may override to `FAIL_CLOSED`.
- When applicable rules disagree, `FAIL_CLOSED` wins.
- `FAIL_OPEN` allows requests with `X-RateLimit-Status: degraded` and increments `ratelimiter_bypassed_total`.
- `FAIL_CLOSED` returns `503 Service Unavailable` with `Retry-After` (default `5s`) and `application/problem+json`.
- If an API key is not in local cache and Redis is unreachable, return `503` since identity cannot be verified.

## Consequences

- Default availability favours keeping traffic flowing during transient Redis faults while clearly marking degraded responses and counting bypassed requests.
- High-risk endpoints can opt into strict protection with `FAIL_CLOSED`.
- After Redis restarts empty, limiter counters reset cleanly and enforcement resumes when the circuit breaker closes.
