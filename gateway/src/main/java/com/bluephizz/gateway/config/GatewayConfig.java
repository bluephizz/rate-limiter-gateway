package com.bluephizz.gateway.config;

import com.bluephizz.gateway.limiter.InMemoryRateLimiter;
import com.bluephizz.gateway.limiter.RateLimiter;
import com.bluephizz.gateway.limiter.RedisLuaRateLimiter;
import com.bluephizz.gateway.policy.PolicyStore;
import com.bluephizz.gateway.policy.YamlPolicyStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;

@Configuration
@EnableConfigurationProperties(GatewayProperties.class)
public class GatewayConfig {

    @Bean
    @ConditionalOnMissingBean(PolicyStore.class)
    public PolicyStore policyStore(GatewayProperties properties) {
        return new YamlPolicyStore(properties);
    }

    @Bean
    @ConditionalOnProperty(name = "gateway.redis.enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean(RateLimiter.class)
    public RateLimiter redisRateLimiter(ReactiveStringRedisTemplate redisTemplate) {
        return new RedisLuaRateLimiter(redisTemplate);
    }

    @Bean
    @ConditionalOnProperty(name = "gateway.redis.enabled", havingValue = "false")
    @ConditionalOnMissingBean(RateLimiter.class)
    public RateLimiter inMemoryRateLimiter() {
        return new InMemoryRateLimiter();
    }
}
