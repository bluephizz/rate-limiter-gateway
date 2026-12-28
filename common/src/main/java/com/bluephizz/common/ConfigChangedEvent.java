package com.bluephizz.common;

public record ConfigChangedEvent(
        String type,
        String id,
        long version
) {
    public static final String CHANNEL = "rl:config:changed";
    public static final String TYPE_TENANT = "TENANT";
    public static final String TYPE_KEY = "KEY";

    public static String tenantKey(String tenantId) {
        return "rl:config:tenant:" + tenantId;
    }

    public static String tenantVersionKey(String tenantId) {
        return "rl:config:tenant:" + tenantId + ":ver";
    }

    public static String apiKeyKey(String keyHash) {
        return "rl:config:key:" + keyHash;
    }

    public static String apiKeyVersionKey(String keyHash) {
        return "rl:config:key:" + keyHash + ":ver";
    }
}
