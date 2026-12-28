package com.bluephizz.gateway.config;

import com.bluephizz.gateway.limiter.InMemoryRateLimiter;
import com.bluephizz.gateway.limiter.RateLimiter;
import com.bluephizz.gateway.limiter.RedisLuaRateLimiter;
import com.bluephizz.gateway.limiter.ResilientRateLimiter;
import com.bluephizz.gateway.metrics.RateLimiterMetrics;
import com.bluephizz.gateway.policy.CachingRedisPolicyStore;
import com.bluephizz.gateway.policy.ConfigChangeSubscriber;
import com.bluephizz.gateway.policy.PolicyStore;
import com.bluephizz.gateway.policy.YamlPolicyStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.lettuce.core.ClientOptions;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.data.redis.LettuceClientConfigurationBuilderCustomizer;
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
    public LettuceClientConfigurationBuilderCustomizer lettuceClientCustomizer(
            @Value("${spring.data.redis.connect-timeout:2s}") Duration connectTimeout
    ) {
        return builder -> builder
                // Allow enough headroom for DNS + TCP + HELLO handshake on container startup;
                // strict 50ms command timeout is enforced reactively on limiter & cache lookups.
                .commandTimeout(connectTimeout)
                .clientOptions(ClientOptions.builder()
                        .autoReconnect(true)
                        .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                        .socketOptions(io.lettuce.core.SocketOptions.builder()
                                .connectTimeout(connectTimeout)
                                .build())
                        .build());
    }

    @Bean
    @ConditionalOnMissingBean(CircuitBreakerRegistry.class)
    public CircuitBreakerRegistry circuitBreakerRegistry(
            @Value("${gateway.circuit-breaker.sliding-window-size:10}") int slidingWindowSize,
            @Value("${gateway.circuit-breaker.failure-rate-threshold:50}") float failureRateThreshold,
            @Value("${gateway.circuit-breaker.wait-duration-in-open-state-ms:5000}") long waitDurationOpenMs,
            @Value("${gateway.circuit-breaker.permitted-calls-in-half-open-state:3}") int halfOpenCalls,
            @Value("${gateway.circuit-breaker.minimum-number-of-calls:5}") int minimumCalls
    ) {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowSize(slidingWindowSize)
                .failureRateThreshold(failureRateThreshold)
                .waitDurationInOpenState(Duration.ofMillis(waitDurationOpenMs))
                .permittedNumberOfCallsInHalfOpenState(halfOpenCalls)
                .minimumNumberOfCalls(minimumCalls)
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .build();
        return CircuitBreakerRegistry.of(config);
    }

    @Bean
    @ConditionalOnProperty(name = "gateway.redis.enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnMissingBean(PolicyStore.class)
    public CachingRedisPolicyStore cachingRedisPolicyStore(
            ReactiveStringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            GatewayProperties properties,
            RateLimiterMetrics metrics,
            @Value("${spring.data.redis.timeout:50ms}") Duration commandTimeout
    ) {
        CachingRedisPolicyStore store = new CachingRedisPolicyStore(
                redisTemplate,
                objectMapper,
                Duration.ofSeconds(properties.getCacheRefreshSeconds()),
                Duration.ofSeconds(properties.getUnknownKeyCacheTtlSeconds()),
                properties.getUnknownKeyCacheMaxSize(),
                commandTimeout
        );
        metrics.bindCacheHitRate("tenant", () -> store.getTenantCache().synchronous().stats().hitRate());
        metrics.bindCacheHitRate("api_key", () -> store.getKeyCache().synchronous().stats().hitRate());
        return store;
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
    public ResilientRateLimiter resilientRedisRateLimiter(
            ReactiveStringRedisTemplate redisTemplate,
            CircuitBreakerRegistry circuitBreakerRegistry,
            GatewayProperties properties,
            RateLimiterMetrics metrics,
            @Value("${spring.data.redis.timeout:50ms}") Duration commandTimeout
    ) {
        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker("redisLimiter");
        RedisLuaRateLimiter delegate = new RedisLuaRateLimiter(redisTemplate);
        return new ResilientRateLimiter(delegate, breaker, commandTimeout, properties.getDefaultFailureMode(), metrics);
    }

    @Bean
    @ConditionalOnProperty(name = "gateway.redis.enabled", havingValue = "false")
    @ConditionalOnMissingBean(RateLimiter.class)
    public RateLimiter inMemoryRateLimiter() {
        return new InMemoryRateLimiter();
    }
}
