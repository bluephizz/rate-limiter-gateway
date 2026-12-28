package com.bluephizz.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bluephizz.admin.publish.SnapshotPublisher;
import com.bluephizz.admin.security.AdminAuthFilter;
import com.bluephizz.common.Algorithm;
import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.ApiKeyHasher;
import com.bluephizz.common.ConfigChangedEvent;
import com.bluephizz.common.FailureMode;
import com.bluephizz.common.PolicyRule;
import com.bluephizz.common.TenantSnapshot;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "admin.api-key=test-admin-secret",
                "admin.reconcile-interval-ms=600000"
        }
)
class AdminApiContextTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private SnapshotPublisher publisher;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void adminAuthFilterFailsStartupWhenKeyBlank() {
        assertThatThrownBy(() -> new AdminAuthFilter(""))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new AdminAuthFilter("   "))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void missingOrWrongAdminKeyReturns401() {
        ResponseEntity<String> missing = rest.getForEntity("/admin/v1/tenants", String.class);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        HttpHeaders wrong = new HttpHeaders();
        wrong.set("X-Admin-Key", "wrong-secret");
        ResponseEntity<String> bad = rest.exchange("/admin/v1/tenants", HttpMethod.GET, new HttpEntity<>(wrong), String.class);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void fullCrudPublishesVersionedSnapshotsAndTombstones() throws Exception {
        HttpHeaders headers = adminHeaders();

        // Create tenant
        ResponseEntity<JsonNode> tenantResp = rest.exchange(
                "/admin/v1/tenants",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("id", "acme", "name", "Acme Corp", "enabled", true), headers),
                JsonNode.class
        );
        assertThat(tenantResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(tenantResp.getBody().get("snapshotVersion").asLong()).isEqualTo(1L);

        // Create API key (raw key shown once; only SHA-256 hash in DB)
        ResponseEntity<JsonNode> keyResp = rest.exchange(
                "/admin/v1/api-keys",
                HttpMethod.POST,
                new HttpEntity<>(Map.of("tenantId", "acme"), headers),
                JsonNode.class
        );
        assertThat(keyResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String rawKey = keyResp.getBody().get("apiKey").asText();
        String expectedHash = ApiKeyHasher.sha256Hex(rawKey);
        assertThat(keyResp.getBody().get("entry").get("keyHash").asText()).isEqualTo(expectedHash);

        Integer storedCount = jdbc.queryForObject(
                "SELECT count(*) FROM api_keys WHERE key_hash = ?", Integer.class, expectedHash);
        assertThat(storedCount).isEqualTo(1);
        Integer rawStored = jdbc.queryForObject(
                "SELECT count(*) FROM api_keys WHERE key_hash = ?", Integer.class, rawKey);
        assertThat(rawStored).isZero();

        // Create policy -> bumps tenant snapshot_version
        ResponseEntity<JsonNode> polResp = rest.exchange(
                "/admin/v1/policies",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "tenantId", "acme",
                        "routeId", "orders",
                        "algorithm", "TOKEN_BUCKET",
                        "capacity", 50,
                        "refillPerSecond", 10,
                        "failureMode", "FAIL_CLOSED"
                ), headers),
                JsonNode.class
        );
        assertThat(polResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID policyId = UUID.fromString(polResp.getBody().get("id").asText());

        String snapJson = redis.opsForValue().get(ConfigChangedEvent.tenantKey("acme"));
        TenantSnapshot snap = objectMapper.readValue(snapJson, TenantSnapshot.class);
        assertThat(snap.snapshotVersion()).isEqualTo(2L);
        assertThat(snap.policies()).hasSize(1);
        assertThat(snap.policies().get(0).id()).isEqualTo(policyId);

        // Older snapshot version MUST be rejected atomically by Lua
        boolean wroteOlder = publisher.publishTenant(new TenantSnapshot("acme", "Stale", true, 1L, List.of()));
        assertThat(wroteOlder).isFalse();
        TenantSnapshot afterReject = objectMapper.readValue(
                redis.opsForValue().get(ConfigChangedEvent.tenantKey("acme")), TenantSnapshot.class);
        assertThat(afterReject.snapshotVersion()).isEqualTo(2L);

        // Equal snapshot version returns true (idempotent repair) without churning Pub/Sub
        boolean wroteSame = publisher.publishTenant(snap);
        assertThat(wroteSame).isTrue();

        // Revoke API key -> soft delete + tombstone published with bumped version
        ResponseEntity<JsonNode> revokeResp = rest.exchange(
                "/admin/v1/api-keys/" + expectedHash,
                HttpMethod.DELETE,
                new HttpEntity<>(headers),
                JsonNode.class
        );
        assertThat(revokeResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(revokeResp.getBody().get("enabled").asBoolean()).isFalse();
        assertThat(revokeResp.getBody().get("version").asLong()).isEqualTo(2L);

        ApiKeyEntry keyInRedis = objectMapper.readValue(
                redis.opsForValue().get(ConfigChangedEvent.apiKeyKey(expectedHash)), ApiKeyEntry.class);
        assertThat(keyInRedis.enabled()).isFalse();
        assertThat(keyInRedis.version()).isEqualTo(2L);

        // Reject invalid policy parameters (sliding window > 10000)
        ResponseEntity<String> invalidPol = rest.exchange(
                "/admin/v1/policies",
                HttpMethod.POST,
                new HttpEntity<>(Map.of(
                        "tenantId", "acme",
                        "algorithm", "SLIDING_WINDOW_LOG",
                        "windowMs", 60000,
                        "limitCount", 20000
                ), headers),
                String.class
        );
        assertThat(invalidPol.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private HttpHeaders adminHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Admin-Key", "test-admin-secret");
        return headers;
    }
}
