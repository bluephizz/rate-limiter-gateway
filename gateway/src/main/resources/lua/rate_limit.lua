-- Combined atomic multi-tier rate limiter (Token Bucket + Sliding Window Log)
-- Uses redis.call('TIME') so replica clock skew does not affect enforcement.
--
-- KEYS[1..N]: Redis key for each rule (e.g. rl:{tenantId}:{ruleId}:{ruleVersion}, rl:ip:<ip>)
-- ARGV[1]: number of rules (N)
-- ARGV[2]: unique request id for sliding window ZSET members
-- ARGV[3 + (i-1)*3]: algorithm ("TB" or "SW")
-- ARGV[4 + (i-1)*3]: TB=capacity, SW=limit (capped at 10000)
-- ARGV[5 + (i-1)*3]: TB=refillPerSecond, SW=windowMs
--
-- Returns: {allowed (1|0), limit, remaining, resetMs, retryAfterMs, deniedRule}

local numRules = tonumber(ARGV[1])
local reqId = ARGV[2]

if not numRules or numRules < 1 or #KEYS ~= numRules then
    return redis.error_reply("Invalid rule count")
end

local time = redis.call('TIME')
local nowMicros = tonumber(time[1]) * 1000000 + tonumber(time[2])
local nowMs = math.floor(nowMicros / 1000)

local decisions = {}
local allAllowed = true

-- Pass 1: evaluate all rules without mutating state
for i = 1, numRules do
    local key = KEYS[i]
    local base = 3 + (i - 1) * 3
    local alg = ARGV[base]
    local param1 = tonumber(ARGV[base + 1])
    local param2 = tonumber(ARGV[base + 2])

    if alg == "TB" then
        local capacity = param1
        local refillPerSec = param2
        if not capacity or capacity <= 0 or not refillPerSec or refillPerSec <= 0 then
            return redis.error_reply("Invalid token bucket parameters")
        end

        local data = redis.call('HMGET', key, 'tokens', 'lastRefillMicros')
        local tokens = tonumber(data[1])
        local lastRefillMicros = tonumber(data[2])
        if tokens == nil or lastRefillMicros == nil then
            tokens = capacity
            lastRefillMicros = nowMicros
        else
            local elapsedMicros = nowMicros - lastRefillMicros
            if elapsedMicros < 0 then
                elapsedMicros = 0
            end
            local refilled = (elapsedMicros / 1000000.0) * refillPerSec
            tokens = math.min(capacity, tokens + refilled)
        end

        local ttlMs = math.min(31536000000, math.max(1000, math.ceil((capacity / refillPerSec) * 2.0 * 1000.0)))

        if tokens >= 1.0 then
            local after = tokens - 1.0
            local resetMs = math.ceil(((capacity - after) / refillPerSec) * 1000.0)
            decisions[i] = {
                key = key,
                alg = "TB",
                allowed = true,
                limit = capacity,
                remaining = math.floor(after),
                resetMs = resetMs,
                retryAfterMs = 0,
                newTokens = after,
                ttlMs = ttlMs
            }
        else
            allAllowed = false
            local retryAfterMs = math.max(1, math.ceil(((1.0 - tokens) / refillPerSec) * 1000.0))
            local resetMs = math.ceil(((capacity - tokens) / refillPerSec) * 1000.0)
            decisions[i] = {
                key = key,
                alg = "TB",
                allowed = false,
                limit = capacity,
                remaining = 0,
                resetMs = resetMs,
                retryAfterMs = retryAfterMs,
                newTokens = tokens,
                ttlMs = ttlMs
            }
        end
    elseif alg == "SW" then
        local limit = param1
        local windowMs = param2
        if not limit or limit <= 0 or limit > 10000 or not windowMs or windowMs <= 0 then
            return redis.error_reply("Invalid sliding window parameters (limit must be 1..10000)")
        end

        local cutoff = nowMs - windowMs
        local count = redis.call('ZCOUNT', key, '(' .. cutoff, '+inf')
        local oldestEntry = redis.call('ZRANGEBYSCORE', key, '(' .. cutoff, '+inf', 'WITHSCORES', 'LIMIT', 0, 1)

        if count < limit then
            local oldestScore = nowMs
            if oldestEntry and #oldestEntry >= 2 then
                oldestScore = tonumber(oldestEntry[2])
            end
            local resetMs = math.max(0, math.ceil((oldestScore + windowMs) - nowMs))
            decisions[i] = {
                key = key,
                alg = "SW",
                allowed = true,
                limit = limit,
                remaining = limit - (count + 1),
                resetMs = resetMs,
                retryAfterMs = 0,
                cutoff = cutoff,
                windowMs = windowMs
            }
        else
            allAllowed = false
            local oldestScore = nowMs
            if oldestEntry and #oldestEntry >= 2 then
                oldestScore = tonumber(oldestEntry[2])
            end
            local retryAfterMs = math.max(1, math.ceil((oldestScore + windowMs) - nowMs))
            decisions[i] = {
                key = key,
                alg = "SW",
                allowed = false,
                limit = limit,
                remaining = 0,
                resetMs = retryAfterMs,
                retryAfterMs = retryAfterMs,
                cutoff = cutoff,
                windowMs = windowMs
            }
        end
    else
        return redis.error_reply("Unsupported algorithm: " .. tostring(alg))
    end
end

-- Pass 2: commit all rules only if every rule allowed
if allAllowed then
    for i = 1, numRules do
        local d = decisions[i]
        if d.alg == "TB" then
            redis.call('HSET', d.key, 'tokens', tostring(d.newTokens), 'lastRefillMicros', tostring(nowMicros))
            redis.call('PEXPIRE', d.key, d.ttlMs)
        else
            redis.call('ZREMRANGEBYSCORE', d.key, '-inf', d.cutoff)
            local count = redis.call('ZCARD', d.key)
            local member = tostring(nowMs) .. ':' .. reqId .. ':' .. tostring(i)
            redis.call('ZADD', d.key, nowMs, member)
            redis.call('PEXPIRE', d.key, d.windowMs)
        end
    end

    -- Most restrictive allowed rule: lowest remaining, tie-break longest resetMs
    local chosen = decisions[1]
    for i = 2, numRules do
        local cand = decisions[i]
        if cand.remaining < chosen.remaining
                or (cand.remaining == chosen.remaining and cand.resetMs > chosen.resetMs) then
            chosen = cand
        end
    end
    return {1, chosen.limit, chosen.remaining, chosen.resetMs, 0, ""}
end

-- Denied: report the denying rule with the largest retryAfterMs
local worst = nil
for i = 1, numRules do
    local d = decisions[i]
    if not d.allowed then
        if worst == nil or d.retryAfterMs > worst.retryAfterMs then
            worst = d
        end
    end
end
return {0, worst.limit, worst.remaining, worst.resetMs, worst.retryAfterMs, worst.key}
