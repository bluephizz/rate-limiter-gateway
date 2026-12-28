package com.bluephizz.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.bluephizz.common.ApiKeyHasher;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "gateway.redis.enabled=false",
                "gateway.pre-auth-ip-limit.enabled=true",
                "gateway.pre-auth-ip-limit.algorithm=SLIDING_WINDOW_LOG",
                "gateway.pre-auth-ip-limit.window-ms=60000",
                "gateway.pre-auth-ip-limit.limit-count=5",
                "gateway.authenticated-ip-limit.enabled=true",
                "gateway.authenticated-ip-limit.algorithm=SLIDING_WINDOW_LOG",
                "gateway.authenticated-ip-limit.window-ms=60000",
                "gateway.authenticated-ip-limit.limit-count=2",
                "spring.cloud.gateway.server.webflux.trusted-proxies=127\\.0\\.0\\.1",
                "gateway.static-policies.tenants[0].id=tenant-a",
                "gateway.static-policies.tenants[0].name=Tenant A",
                "gateway.static-policies.tenants[0].enabled=true",
                "gateway.static-policies.tenants[1].id=tenant-disabled",
                "gateway.static-policies.tenants[1].name=Disabled Tenant",
                "gateway.static-policies.tenants[1].enabled=false"
        }
)
class RateLimitFilterIntegrationTest {

    private static final String VALID_KEY = "test-key";
    private static final String DISABLED_KEY = "disabled-key";
    private static final String DISABLED_TENANT_KEY = "disabled-tenant-key";

    private static final AtomicReference<String> LAST_TENANT_HEADER = new AtomicReference<>();
    private static final AtomicReference<String> LAST_API_KEY_HEADER = new AtomicReference<>();

    private static DisposableServer backend;

    @DynamicPropertySource
    static void registerBackendUri(DynamicPropertyRegistry registry) {
        backend = HttpServer.create()
                .port(0)
                .handle((req, resp) -> {
                    LAST_TENANT_HEADER.set(req.requestHeaders().get("X-Tenant-Id"));
                    LAST_API_KEY_HEADER.set(req.requestHeaders().get("X-API-Key"));
                    return resp.status(200)
                            .header("Content-Type", "application/json")
                            .sendString(Mono.just("{\"ok\":true}"));
                })
                .bindNow();
        registry.add("BACKEND_URI", () -> "http://localhost:" + backend.port());
        registry.add("gateway.static-policies.api-keys[0].key-hash", () -> ApiKeyHasher.sha256Hex(VALID_KEY));
        registry.add("gateway.static-policies.api-keys[0].tenant-id", () -> "tenant-a");
        registry.add("gateway.static-policies.api-keys[0].enabled", () -> "true");
        registry.add("gateway.static-policies.api-keys[1].key-hash", () -> ApiKeyHasher.sha256Hex(DISABLED_KEY));
        registry.add("gateway.static-policies.api-keys[1].tenant-id", () -> "tenant-a");
        registry.add("gateway.static-policies.api-keys[1].enabled", () -> "false");
        registry.add("gateway.static-policies.api-keys[2].key-hash", () -> ApiKeyHasher.sha256Hex(DISABLED_TENANT_KEY));
        registry.add("gateway.static-policies.api-keys[2].tenant-id", () -> "tenant-disabled");
        registry.add("gateway.static-policies.api-keys[2].enabled", () -> "true");
        registry.add("gateway.static-policies.policies[0].id", () -> "11111111-1111-1111-1111-111111111111");
        registry.add("gateway.static-policies.policies[0].tenant-id", () -> "tenant-a");
        registry.add("gateway.static-policies.policies[0].algorithm", () -> "TOKEN_BUCKET");
        registry.add("gateway.static-policies.policies[0].capacity", () -> "100");
        registry.add("gateway.static-policies.policies[0].refill-per-second", () -> "10");
        registry.add("gateway.static-policies.policies[0].enabled", () -> "true");
    }

    @AfterAll
    static void stopBackend() {
        if (backend != null) {
            backend.disposeNow();
        }
    }

    @Autowired
    private WebTestClient webTestClient;

    @Test
    void missingApiKeyReturns401ProblemJson() {
        webTestClient.get()
                .uri("/api/v1/orders")
                .header("X-Forwarded-For", "198.51.100.1")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(401);
    }

    @Test
    void unknownApiKeyReturns401ProblemJson() {
        webTestClient.get()
                .uri("/api/v1/orders")
                .header("X-API-Key", "unknown-key-value")
                .header("X-Forwarded-For", "198.51.100.2")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(401);
    }

    @Test
    void disabledApiKeyReturns401ProblemJson() {
        webTestClient.get()
                .uri("/api/v1/orders")
                .header("X-API-Key", DISABLED_KEY)
                .header("X-Forwarded-For", "198.51.100.3")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(401);
    }

    @Test
    void disabledTenantReturns401ProblemJson() {
        webTestClient.get()
                .uri("/api/v1/orders")
                .header("X-API-Key", DISABLED_TENANT_KEY)
                .header("X-Forwarded-For", "198.51.100.4")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(401);
    }

    @Test
    void authenticatedIpRuleIsEnforced() {
        for (int i = 0; i < 2; i++) {
            webTestClient.get()
                    .uri("/api/v1/orders")
                    .header("X-API-Key", VALID_KEY)
                    .header("X-Forwarded-For", "203.0.113.55")
                    .exchange()
                    .expectStatus().isOk();
        }
        webTestClient.get()
                .uri("/api/v1/orders")
                .header("X-API-Key", VALID_KEY)
                .header("X-Forwarded-For", "203.0.113.55")
                .exchange()
                .expectStatus().isEqualTo(429)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().exists("Retry-After");
    }

    @Test
    void validKeySanitizesHeadersAndAddsRateLimitHeaders() {
        LAST_TENANT_HEADER.set(null);
        LAST_API_KEY_HEADER.set("should-be-cleared");

        webTestClient.get()
                .uri("/api/v1/orders")
                .header("X-API-Key", VALID_KEY)
                .header("X-Tenant-Id", "spoofed-tenant")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().exists("X-RateLimit-Limit")
                .expectHeader().exists("X-RateLimit-Remaining")
                .expectHeader().exists("X-RateLimit-Reset");

        assertThat(LAST_TENANT_HEADER.get()).isEqualTo("tenant-a");
        assertThat(LAST_API_KEY_HEADER.get()).isNull();
    }

    @Test
    void preAuthIpLimitBlocksInvalidKeyFloodBefore401() {
        for (int i = 0; i < 5; i++) {
            webTestClient.get()
                    .uri("/api/v1/search")
                    .header("X-API-Key", "bad-key-" + i)
                    .header("X-Forwarded-For", "198.51.100.77")
                    .exchange()
                    .expectStatus().isUnauthorized();
        }

        webTestClient.get()
                .uri("/api/v1/search")
                .header("X-API-Key", "bad-key-flood")
                .header("X-Forwarded-For", "198.51.100.77")
                .exchange()
                .expectStatus().isEqualTo(429)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().exists("Retry-After")
                .expectHeader().exists("X-RateLimit-Limit")
                .expectHeader().exists("X-RateLimit-Remaining")
                .expectHeader().exists("X-RateLimit-Reset");
    }
}
