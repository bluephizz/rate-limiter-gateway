# Progress

## Current Phase
Phase 0: Skeleton (DONE — tagged `phase-0`)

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
