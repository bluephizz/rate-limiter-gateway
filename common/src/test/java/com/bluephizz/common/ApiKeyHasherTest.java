package com.bluephizz.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ApiKeyHasherTest {

    @Test
    void sha256HexMatchesKnownDigest() {
        String hash = ApiKeyHasher.sha256Hex("test-key");
        assertThat(hash).hasSize(64)
                .isEqualTo("62af8704764faf8ea82fc61ce9c4c3908b6cb97d463a634e9e587d7c885db0ef");
    }

    @Test
    void constantTimeEqualsHandlesMatchAndMismatch() {
        assertThat(ApiKeyHasher.constantTimeEquals("abc", "abc")).isTrue();
        assertThat(ApiKeyHasher.constantTimeEquals("abc", "abd")).isFalse();
        assertThat(ApiKeyHasher.constantTimeEquals(null, "abc")).isFalse();
    }

    @Test
    void policyRuleRedisKeyFollowsContract() {
        UUID id = UUID.fromString("11111111-1111-1111-1111-111111111111");
        PolicyRule rule = new PolicyRule(
                id, "tenant-a", "orders", Algorithm.TOKEN_BUCKET,
                100, BigDecimal.TEN, null, null, FailureMode.FAIL_OPEN, 3L, true
        );
        assertThat(rule.redisKey()).isEqualTo("rl:tenant-a:11111111-1111-1111-1111-111111111111:3");
    }
}
