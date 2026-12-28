# Distributed Rate Limiter & API Gateway

A Spring Cloud Gateway (WebFlux) API gateway that enforces per-tenant, per-route, and IP rate limits globally across multiple replicas using atomic Redis Lua scripts, with predictable failure handling when Redis is unavailable.

Spring Cloud Gateway ships a built-in Redis rate limiter. This project implements its own to support two algorithms (token bucket and sliding window log), atomic multi-tier checks in a single Lua evaluation, and explicit fail-open / fail-closed behaviour.

## Quick Start (Phase 0 Skeleton)

```bash
./mvnw clean package -DskipTests
docker compose -f infra/compose.yaml up --build -d
curl -i http://localhost:8080/api/v1/orders
```
