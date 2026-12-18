-- Atomic Token Bucket acquire script for RPM and TPM rate limiting.
-- Uses Redis server TIME so gateway instances cannot drift due to pod clock skew.
--
-- KEYS[1] : Bucket hash key, e.g. rl:{tenantId}:rpm or rl:{tenantId}:tpm
-- ARGV[1] : capacity (max burst tokens in bucket)
-- ARGV[2] : refill rate per second (e.g. rpm_limit / 60.0)
-- ARGV[3] : cost for this request (1 for RPM, estimated tokens for TPM)
--
-- Returns: { allowed (1 or 0), floor(remaining_tokens), retry_after_ms }

local capacity = tonumber(ARGV[1])
local rate     = tonumber(ARGV[2])
local cost     = tonumber(ARGV[3])

if capacity == nil or capacity <= 0 or rate == nil or rate <= 0 then
    return { 0, 0, 60000 }
end

if cost == nil or cost < 0 then
    cost = 0
end

local t   = redis.call('TIME')
local now = t[1] * 1000 + math.floor(t[2] / 1000)

local data   = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(data[1])
local ts     = tonumber(data[2])

if tokens == nil or ts == nil then
    tokens = capacity
    ts = now
end

local elapsed_ms = math.max(0, now - ts)
tokens = math.min(capacity, tokens + (elapsed_ms / 1000.0) * rate)

local allowed  = 0
local retry_ms = 0

if tokens >= cost then
    tokens  = tokens - cost
    allowed = 1
else
    retry_ms = math.ceil((cost - tokens) / rate * 1000.0)
end

redis.call('HSET', KEYS[1], 'tokens', string.format('%.6f', tokens), 'ts', string.format('%.0f', now))
local ttl_ms = math.max(1000, math.ceil((capacity / rate) * 1000.0) * 2)
redis.call('PEXPIRE', KEYS[1], ttl_ms)

return { allowed, math.floor(tokens), retry_ms }
