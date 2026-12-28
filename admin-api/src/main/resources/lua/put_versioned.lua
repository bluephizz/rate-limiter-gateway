-- Atomically store a versioned JSON snapshot if incomingVersion >= storedVersion.
-- KEYS[1]: snapshot key (e.g. rl:config:tenant:{id} or rl:config:key:{hash})
-- KEYS[2]: version key (e.g. rl:config:tenant:{id}:ver or rl:config:key:{hash}:ver)
-- ARGV[1]: incomingVersion (integer)
-- ARGV[2]: JSON payload
--
-- Returns:
--   0 if rejected as stale (incomingVersion < currentVersion)
--   1 if newly written or strictly newer (caller should publish Pub/Sub event)
--   2 if equal version already stored (idempotent repair, caller skips Pub/Sub)

local incomingVersion = tonumber(ARGV[1])
local currentVersion = tonumber(redis.call('GET', KEYS[2]) or '0')

if not incomingVersion then
    return redis.error_reply("Invalid version")
end

if incomingVersion < currentVersion then
    return 0
end

local result = 1
if incomingVersion == currentVersion then
    result = 2
end

redis.call('SET', KEYS[1], ARGV[2])
redis.call('SET', KEYS[2], tostring(incomingVersion))
return result
