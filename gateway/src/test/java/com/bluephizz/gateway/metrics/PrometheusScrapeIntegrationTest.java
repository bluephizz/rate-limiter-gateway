package com.bluephizz.gateway.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.bluephizz.common.Algorithm;
import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.ApiKeyHasher;
import com.bluephizz.common.ConfigChangedEvent;
import com.bluephizz.common.FailureMode;
import com.bluephizz.common.PolicyRule;
import com.bluephizz.common.TenantSnapshot;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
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
@AutoConfigureObservability
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "gateway.redis.enabled=true",
                "gateway.pre-auth-ip-limit.enabled=true",
                "gateway.pre-auth-ip-limit.algorithm=SLIDING_WINDOW_LOG",
                "gateway.pre-auth-ip-limit.window-ms=60000",
                "gateway.pre-auth-ip-limit.limit-count=100",
                "management.endpoints.web.exposure.include=health,info,prometheus",
                "management.health.redis.enabled=false"
        }
)
class PrometheusScrapeIntegrationTest {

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
    private ObjectMapper mapper;

    @Test
    void prometheusEndpointExposesBoundedRateLimiterMetricsAfterRequests() throws Exception {
        String key = "metrics-test-key";
        String keyHash = ApiKeyHasher.sha256Hex(key);
        TenantSnapshot tenant = new TenantSnapshot("t-metrics", "Metrics", true, 1L, List.of(
                new PolicyRule(UUID.randomUUID(), "t-metrics", "orders", Algorithm.TOKEN_BUCKET,
                        50, BigDecimal.TEN, null, null, FailureMode.FAIL_OPEN, 1L, true)
        ));
        redis.opsForValue().set(ConfigChangedEvent.tenantKey("t-metrics"), mapper.writeValueAsString(tenant)).block();
        redis.opsForValue().set(ConfigChangedEvent.apiKeyKey(keyHash),
                mapper.writeValueAsString(new ApiKeyEntry(keyHash, "t-metrics", true, 1L))).block();

        webTestClient.get().uri("/api/v1/orders")
                .header("X-API-Key", "invalid-for-preauth")
                .exchange()
                .expectStatus().isUnauthorized();

        webTestClient.get().uri("/api/v1/orders")
                .header("X-API-Key", key)
                .exchange()
                .expectStatus().isOk();

        String body = webTestClient.get().uri("/actuator/prometheus")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();

        assertThat(body)
                .contains("ratelimiter_decisions_total")
                .contains("route=\"pre-auth\"")
                .contains("route=\"orders\"")
                .contains("ratelimiter_check_duration_seconds_bucket")
                .contains("ratelimiter_circuit_breaker_state")
                .contains("ratelimiter_bypassed_total")
                .contains("ratelimiter_cache_hit_rate")
                .doesNotContain("t-metrics")
                .doesNotContain("metrics-test-key")
                .doesNotContain("invalid-for-preauth");
    }
}
