package com.bluephizz.gateway.policy;

import com.bluephizz.common.ConfigChangedEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.ReactiveRedisMessageListenerContainer;
import reactor.core.Disposable;

public class ConfigChangeSubscriber {

    private static final Logger log = LoggerFactory.getLogger(ConfigChangeSubscriber.class);

    private final ReactiveRedisMessageListenerContainer container;
    private final CachingRedisPolicyStore policyStore;
    private final ObjectMapper objectMapper;
    private Disposable subscription;

    public ConfigChangeSubscriber(
            ReactiveRedisMessageListenerContainer container,
            CachingRedisPolicyStore policyStore,
            ObjectMapper objectMapper
    ) {
        this.container = container;
        this.policyStore = policyStore;
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    public void start() {
        subscription = container.receive(ChannelTopic.of(ConfigChangedEvent.CHANNEL))
                .doOnNext(msg -> {
                    try {
                        ConfigChangedEvent event = objectMapper.readValue(msg.getMessage(), ConfigChangedEvent.class);
                        policyStore.onConfigChanged(event);
                    } catch (Exception e) {
                        log.warn("Failed to process {} message: {}", ConfigChangedEvent.CHANNEL, e.getMessage());
                    }
                })
                .doOnError(err -> log.warn("Pub/Sub error on {}: {}", ConfigChangedEvent.CHANNEL, err.getMessage()))
                .retry()
                .subscribe();
    }

    @PreDestroy
    public void stop() {
        if (subscription != null && !subscription.isDisposed()) {
            subscription.dispose();
        }
    }
}
