#!/usr/bin/env bash
set -euo pipefail

K6_IMAGE="grafana/k6:0.55.2"
NETWORK="rate-limiter-gateway_default"
ADMIN_URL="${ADMIN_URL:-http://localhost:8082}"
ADMIN_KEY="${ADMIN_API_KEY:-dev-admin-key-change-me}"
PROM_URL="${PROM_URL:-http://localhost:9090}"
OUT_DIR="benchmarks/results"

mkdir -p "$OUT_DIR"

# Record system info & versions
{
  echo "=== Date ==="
  date -u +"%Y-%m-%dT%H:%M:%SZ"
  echo "=== CPU ==="
  lscpu | grep -E "Model name|CPU\(s\):|Thread|Core" || uname -m
  echo "=== Memory ==="
  free -h
  echo "=== Kernel ==="
  uname -sr
  echo "=== Java ==="
  java -version 2>&1
  echo "=== Docker ==="
  docker --version
  echo "=== Compose ==="
  docker compose version
  echo "=== k6 Image ==="
  echo "$K6_IMAGE"
  echo "=== Note ==="
  echo "Load generator (k6 container) shares the host machine with all services under test."
} > "$OUT_DIR/environment.txt"

# Seed tenants & policies via Admin API
echo "Seeding benchmark tenants..."
curl -sf -X POST "$ADMIN_URL/admin/v1/tenants" \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_KEY" \
  -d '{"id":"bench-high","name":"Benchmark High Limit","enabled":true}' > /dev/null

HIGH_KEY=$(curl -sf -X POST "$ADMIN_URL/admin/v1/api-keys" \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_KEY" \
  -d '{"tenantId":"bench-high"}' | python3 -c "import sys,json; print(json.load(sys.stdin)['apiKey'])")

curl -sf -X POST "$ADMIN_URL/admin/v1/policies" \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_KEY" \
  -d '{"tenantId":"bench-high","routeId":"orders","algorithm":"TOKEN_BUCKET","capacity":100000,"refillPerSecond":100000,"failureMode":"FAIL_OPEN"}' > /dev/null

curl -sf -X POST "$ADMIN_URL/admin/v1/tenants" \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_KEY" \
  -d '{"id":"bench-low","name":"Benchmark Low Limit","enabled":true}' > /dev/null

LOW_KEY=$(curl -sf -X POST "$ADMIN_URL/admin/v1/api-keys" \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_KEY" \
  -d '{"tenantId":"bench-low"}' | python3 -c "import sys,json; print(json.load(sys.stdin)['apiKey'])")

curl -sf -X POST "$ADMIN_URL/admin/v1/policies" \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_KEY" \
  -d '{"tenantId":"bench-low","routeId":"orders","algorithm":"SLIDING_WINDOW_LOG","windowMs":60000,"limitCount":100,"failureMode":"FAIL_OPEN"}' > /dev/null

curl -sf -X POST "$ADMIN_URL/admin/v1/tenants" \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_KEY" \
  -d '{"id":"bench-burst","name":"Benchmark Burst","enabled":true}' > /dev/null

BURST_KEY=$(curl -sf -X POST "$ADMIN_URL/admin/v1/api-keys" \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_KEY" \
  -d '{"tenantId":"bench-burst"}' | python3 -c "import sys,json; print(json.load(sys.stdin)['apiKey'])")

curl -sf -X POST "$ADMIN_URL/admin/v1/policies" \
  -H "Content-Type: application/json" -H "X-Admin-Key: $ADMIN_KEY" \
  -d '{"tenantId":"bench-burst","routeId":"orders","algorithm":"TOKEN_BUCKET","capacity":50,"refillPerSecond":1,"failureMode":"FAIL_OPEN"}' > /dev/null

sleep 2

# Warm up cache for bench-high
for i in $(seq 1 20); do
  curl -sf -o /dev/null -H "X-API-Key: $HIGH_KEY" "http://localhost:${GATEWAY_PORT:-18080}/api/v1/orders" || true
done

echo "Running baseline (3x)..."
for run in 1 2 3; do
  docker run --rm --network "$NETWORK" \
    -v "$(pwd)/load-tests:/scripts:ro" \
    "$K6_IMAGE" run /scripts/baseline.js > "$OUT_DIR/baseline-run${run}.txt" 2>&1
done

echo "Running through-gateway (3x)..."
for run in 1 2 3; do
  docker run --rm --network "$NETWORK" \
    -e "API_KEY=$HIGH_KEY" \
    -v "$(pwd)/load-tests:/scripts:ro" \
    "$K6_IMAGE" run /scripts/through-gateway.js > "$OUT_DIR/through-gateway-run${run}.txt" 2>&1
done

sleep 6
echo "Capturing Prometheus limiter latency histogram..."
curl -sfG "$PROM_URL/api/v1/query" --data-urlencode 'query=histogram_quantile(0.50, sum by (le) (rate(ratelimiter_check_duration_seconds_bucket[2m])))' > "$OUT_DIR/prom-limiter-p50.json"
curl -sfG "$PROM_URL/api/v1/query" --data-urlencode 'query=histogram_quantile(0.95, sum by (le) (rate(ratelimiter_check_duration_seconds_bucket[2m])))' > "$OUT_DIR/prom-limiter-p95.json"
curl -sfG "$PROM_URL/api/v1/query" --data-urlencode 'query=histogram_quantile(0.99, sum by (le) (rate(ratelimiter_check_duration_seconds_bucket[2m])))' > "$OUT_DIR/prom-limiter-p99.json"

echo "Running over-limit..."
docker run --rm --network "$NETWORK" \
  -e "API_KEY=$LOW_KEY" \
  -v "$(pwd)/load-tests:/scripts:ro" \
  "$K6_IMAGE" run /scripts/over-limit.js > "$OUT_DIR/over-limit.txt" 2>&1

echo "Running burst..."
docker run --rm --network "$NETWORK" \
  -e "API_KEY=$BURST_KEY" \
  -v "$(pwd)/load-tests:/scripts:ro" \
  "$K6_IMAGE" run /scripts/burst.js > "$OUT_DIR/burst.txt" 2>&1

echo "Running chaos (stop and restart Redis mid-run)..."
docker run --rm --network "$NETWORK" \
  -e "API_KEY=$HIGH_KEY" \
  -v "$(pwd)/load-tests:/scripts:ro" \
  "$K6_IMAGE" run /scripts/chaos.js > "$OUT_DIR/chaos.txt" 2>&1 &
K6_PID=$!
sleep 5
docker stop rate-limiter-gateway-redis-1 > /dev/null
sleep 6
docker start rate-limiter-gateway-redis-1 > /dev/null
wait "$K6_PID"

echo "Done. Raw outputs saved to $OUT_DIR/"
