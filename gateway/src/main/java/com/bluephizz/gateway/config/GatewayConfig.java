package com.bluephizz.gateway.config;

import com.bluephizz.gateway.limiter.InMemoryRateLimiter;
import com.bluephizz.gateway.limiter.RateLimiter;
import com.bluephizz.gateway.policy.PolicyStore;
import com.bluephizz.gateway.policy.YamlPolicyStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(GatewayProperties.class)
public class GatewayConfig {

    @Bean
    @ConditionalOnMissingBean(PolicyStore.class)
    public PolicyStore policyStore(GatewayProperties properties) {
        return new YamlPolicyStore(properties);
    }

    @Bean
    @ConditionalOnMissingBean(RateLimiter.class)
    public RateLimiter rateLimiter() {
        return new InMemoryRateLimiter();
    }
}
