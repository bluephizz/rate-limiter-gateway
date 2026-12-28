package com.bluephizz.gateway.limiter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.bluephizz.common.Algorithm;
import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.ApiKeyHasher;
import com.bluephizz.common.ConfigChangedEvent;
import com.bluephizz.common.FailureMode;
import com.bluephizz.common.PolicyRule;
import com.bluephizz.common.TenantSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

@Testcontainers
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "gateway.redis.enabled=true",
                "gateway.default-failure-mode=FAIL_OPEN",
                "gateway.redis-unavailable-retry-after-seconds=5",
                "gateway.circuit-breaker.sliding-window-size=4",
                "gateway.circuit-breaker.minimum-number-of-calls=2",
                "gateway.circuit-breaker.failure-rate-threshold=50",
                "gateway.circuit-breaker.wait-duration-in-open-state-ms=500",
                "gateway.circuit-breaker.permitted-calls-in-half-open-state=2",
                "spring.data.redis.timeout=50ms",
                "management.health.redis.enabled=false"
        }
)
class ResilienceIntegrationTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withExposedPorts(6379);

    private static DisposableServer backend;

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        backend = HttpServer.create()
                .port(0)
                .handle((req, resp) -> resp.status(200)
                        .header("Content-Type", "application/json")
                        .sendString(Mono.just("{\"ok\":true}")))
                .bindNow();
        registry.add("BACKEND_URI", () -> "http://localhost:" + backend.port());
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @AfterAll
    static void stopBackend() {
        if (backend != null) {
            backend.disposeNow();
        }
    }

    @Autowired
    private WebTestClient webTestClient;

    @Autowired
    private ReactiveStringRedisTemplate redis;

    @Autowired
    private ResilientRateLimiter resilientRateLimiter;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void failOpenFailClosedDisagreementAndRecoveryWorkWhenRedisIsPaused() throws Exception {
        String openKey = "open-tenant-key";
        String openHash = ApiKeyHasher.sha256Hex(openKey);
        String mixedKey = "mixed-tenant-key";
        String mixedHash = ApiKeyHasher.sha256Hex(mixedKey);
        String uncachedKey = "never-seen-key";

        TenantSnapshot openTenant = new TenantSnapshot("t-open", "Open", true, 1L, List.of(
                new PolicyRule(UUID.randomUUID(), "t-open", null, Algorithm.SLIDING_WINDOW_LOG,
                        null, null, 60_000L, 100, FailureMode.FAIL_OPEN, 1L, true)
        ));
        // Mixed tenant has both FAIL_OPEN and FAIL_CLOSED -> FAIL_CLOSED must win!
        TenantSnapshot mixedTenant = new TenantSnapshot("t-mixed", "Mixed", true, 1L, List.of(
                new PolicyRule(UUID.randomUUID(), "t-mixed", null, Algorithm.SLIDING_WINDOW_LOG,
                        null, null, 60_000L, 100, FailureMode.FAIL_OPEN, 1L, true),
                new PolicyRule(UUID.randomUUID(), "t-mixed", "orders", Algorithm.TOKEN_BUCKET,
                        50, BigDecimal.TEN, null, null, FailureMode.FAIL_CLOSED, 1L, true)
        ));

        redis.opsForValue().set(ConfigChangedEvent.tenantKey("t-open"), mapper.writeValueAsString(openTenant)).block();
        redis.opsForValue().set(ConfigChangedEvent.apiKeyKey(openHash),
                mapper.writeValueAsString(new ApiKeyEntry(openHash, "t-open", true, 1L))).block();
        redis.opsForValue().set(ConfigChangedEvent.tenantKey("t-mixed"), mapper.writeValueAsString(mixedTenant)).block();
        redis.opsForValue().set(ConfigChangedEvent.apiKeyKey(mixedHash),
                mapper.writeValueAsString(new ApiKeyEntry(mixedHash, "t-mixed", true, 1L))).block();

        // Warm cache while Redis is healthy
        webTestClient.get().uri("/api/v1/orders")
                .header("X-API-Key", openKey)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-RateLimit-Limit");

        webTestClient.get().uri("/api/v1/orders")
                .header("X-API-Key", mixedKey)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-RateLimit-Limit");

        long bypassedBefore = resilientRateLimiter.getBypassedRequests();
        java.util.List<CircuitBreaker.State> seenStates = new java.util.concurrent.CopyOnWriteArrayList<>();
        resilientRateLimiter.getCircuitBreaker().getEventPublisher()
                .onStateTransition(ev -> seenStates.add(ev.getStateTransition().getToState()));

        // Pause Redis mid-traffic to simulate total outage / timeout
        REDIS.getDockerClient().pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            // 1. FAIL_CLOSED wins when rules disagree EVEN while breaker is CLOSED -> 503 fast (<< 2s connect timeout)
            assertThat(resilientRateLimiter.getCircuitBreaker().getState())
                    .isEqualTo(CircuitBreaker.State.CLOSED);
            long t0 = System.nanoTime();
            webTestClient.get().uri("/api/v1/orders")
                    .header("X-API-Key", mixedKey)
                    .exchange()
                    .expectStatus().isEqualTo(503)
                    .expectHeader().valueEquals("Retry-After", "5")
                    .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
            long elapsedMs = Duration.ofNanos(System.nanoTime() - t0).toMillis();
            assertThat(elapsedMs).isLessThan(500L);

            // 2. FAIL_OPEN cached key -> 200 with X-RateLimit-Status: degraded (second failure opens breaker)
            webTestClient.get().uri("/api/v1/orders")
                    .header("X-API-Key", openKey)
                    .exchange()
                    .expectStatus().isOk()
                    .expectHeader().valueEquals("X-RateLimit-Status", "degraded");

            assertThat(resilientRateLimiter.getBypassedRequests()).isGreaterThan(bypassedBefore);
            assertThat(resilientRateLimiter.getCircuitBreaker().getState())
                    .isEqualTo(CircuitBreaker.State.OPEN);

            // 3. Uncached key while Redis is down -> 503 fast (identity cannot be verified)
            long t1 = System.nanoTime();
            webTestClient.get().uri("/api/v1/orders")
                    .header("X-API-Key", uncachedKey)
                    .exchange()
                    .expectStatus().isEqualTo(503)
                    .expectHeader().valueEquals("Retry-After", "5")
                    .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(Duration.ofNanos(System.nanoTime() - t1).toMillis()).isLessThan(500L);
        } finally {
            REDIS.getDockerClient().unpauseContainerCmd(REDIS.getContainerId()).exec();
        }

        // Wait for breaker waitDurationInOpenState (500ms) -> HALF_OPEN -> CLOSED and enforcement resumes
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            webTestClient.get().uri("/api/v1/orders")
                    .header("X-API-Key", openKey)
                    .exchange()
                    .expectStatus().isOk()
                    .expectHeader().exists("X-RateLimit-Limit")
                    .expectHeader().doesNotExist("X-RateLimit-Status");
            assertThat(resilientRateLimiter.getCircuitBreaker().getState())
                    .isEqualTo(CircuitBreaker.State.CLOSED);
        });
        assertThat(seenStates).contains(
                CircuitBreaker.State.OPEN,
                CircuitBreaker.State.HALF_OPEN,
                CircuitBreaker.State.CLOSED);
    }
}
