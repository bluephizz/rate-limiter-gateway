package com.bluephizz.common;

public record ApiKeyEntry(
        String keyHash,
        String tenantId,
        boolean enabled,
        long version
) {
    public static ApiKeyEntry tombstone(String keyHash, String tenantId, long version) {
        return new ApiKeyEntry(keyHash, tenantId, false, version);
    }
}
