package com.bluephizz.gateway.config;

import com.bluephizz.gateway.limiter.InMemoryRateLimiter;
import com.bluephizz.gateway.limiter.RateLimiter;
import com.bluephizz.gateway.limiter.RedisLuaRateLimiter;
import com.bluephizz.gateway.policy.CachingRedisPolicyStore;
import com.bluephizz.gateway.policy.ConfigChangeSubscriber;
import com.bluephizz.gateway.policy.PolicyStore;
import com.bluephizz.gateway.policy.YamlPolicyStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.ReactiveRedisConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.listener.ReactiveRedisMessageListenerContainer;

@Configuration
@EnableConfigurationProperties(GatewayProperties.class)
public class GatewayConfig {

    @Bean
    @ConditionalOnProperty(name = "gateway.redis.enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean(PolicyStore.class)
    public CachingRedisPolicyStore cachingRedisPolicyStore(
            ReactiveStringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            GatewayProperties properties
    ) {
        return new CachingRedisPolicyStore(
                redisTemplate,
                objectMapper,
                Duration.ofSeconds(properties.getCacheRefreshSeconds()),
                Duration.ofSeconds(properties.getUnknownKeyCacheTtlSeconds()),
                properties.getUnknownKeyCacheMaxSize()
        );
    }

    @Bean
    @ConditionalOnProperty(name = "gateway.redis.enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveRedisMessageListenerContainer redisMessageListenerContainer(
            ReactiveRedisConnectionFactory connectionFactory
    ) {
        return new ReactiveRedisMessageListenerContainer(connectionFactory);
    }

    @Bean
    @ConditionalOnProperty(name = "gateway.redis.enabled", havingValue = "true", matchIfMissing = true)
    public ConfigChangeSubscriber configChangeSubscriber(
            ReactiveRedisMessageListenerContainer container,
            CachingRedisPolicyStore policyStore,
            ObjectMapper objectMapper
    ) {
        return new ConfigChangeSubscriber(container, policyStore, objectMapper);
    }

    @Bean
    @ConditionalOnProperty(name = "gateway.redis.enabled", havingValue = "false")
    @ConditionalOnMissingBean(PolicyStore.class)
    public PolicyStore yamlPolicyStore(GatewayProperties properties) {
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
