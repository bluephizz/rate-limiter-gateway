package com.bluephizz.admin.publish;

import com.bluephizz.common.ApiKeyEntry;
import com.bluephizz.common.ConfigChangedEvent;
import com.bluephizz.common.TenantSnapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class SnapshotPublisher {

    private static final Logger log = LoggerFactory.getLogger(SnapshotPublisher.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final DefaultRedisScript<Long> putVersionedScript;

    public SnapshotPublisher(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.putVersionedScript = new DefaultRedisScript<>();
        this.putVersionedScript.setLocation(new ClassPathResource("lua/put_versioned.lua"));
        this.putVersionedScript.setResultType(Long.class);
    }

    public boolean publishTenant(TenantSnapshot snapshot) {
        String json = toJson(snapshot);
        Long written = redisTemplate.execute(
                putVersionedScript,
                List.of(ConfigChangedEvent.tenantKey(snapshot.tenantId()),
                        ConfigChangedEvent.tenantVersionKey(snapshot.tenantId())),
                String.valueOf(snapshot.snapshotVersion()),
                json
        );
        if (written != null && written == 1L) {
            publishEvent(new ConfigChangedEvent(
                    ConfigChangedEvent.TYPE_TENANT, snapshot.tenantId(), snapshot.snapshotVersion()));
            return true;
        }
        if (written != null && written == 2L) {
            return true;
        }
        log.debug("Rejected stale tenant snapshot for tenant={} version={}",
                snapshot.tenantId(), snapshot.snapshotVersion());
        return false;
    }

    public boolean publishApiKey(ApiKeyEntry entry) {
        String json = toJson(entry);
        Long written = redisTemplate.execute(
                putVersionedScript,
                List.of(ConfigChangedEvent.apiKeyKey(entry.keyHash()),
                        ConfigChangedEvent.apiKeyVersionKey(entry.keyHash())),
                String.valueOf(entry.version()),
                json
        );
        if (written != null && written == 1L) {
            publishEvent(new ConfigChangedEvent(
                    ConfigChangedEvent.TYPE_KEY, entry.keyHash(), entry.version()));
            return true;
        }
        if (written != null && written == 2L) {
            return true;
        }
        log.debug("Rejected stale key entry version={}", entry.version());
        return false;
    }

    private void publishEvent(ConfigChangedEvent event) {
        redisTemplate.convertAndSend(ConfigChangedEvent.CHANNEL, toJson(event));
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize config snapshot", e);
        }
    }
}
