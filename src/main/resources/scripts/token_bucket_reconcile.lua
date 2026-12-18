-- Atomic Token Bucket reconcile / refund script.
-- Applies a signed delta (reserved - actual) after refilling up to Redis TIME:
--   - positive delta: refunds unused reserved tokens (or full rollback on failure / cache hit)
--   - negative delta: deducts extra tokens if actual usage exceeded the pre-flight estimate
--
-- KEYS[1] : Bucket hash key, e.g. rl:{tenantId}:rpm or rl:{tenantId}:tpm
-- ARGV[1] : capacity (max tokens in bucket)
-- ARGV[2] : refill rate per second
-- ARGV[3] : signed delta (positive = refund, negative = extra charge)
--
-- Returns: floor(updated_remaining_tokens)

local capacity = tonumber(ARGV[1])
local rate     = tonumber(ARGV[2])
local delta    = tonumber(ARGV[3])

if capacity == nil or capacity <= 0 or rate == nil or rate <= 0 then
    return 0
end

local t   = redis.call('TIME')
local now = t[1] * 1000 + math.floor(t[2] / 1000)

local data   = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(data[1])
local ts     = tonumber(data[2])

if tokens == nil or ts == nil then
    tokens = capacity
    ts = now
else
    local elapsed_ms = math.max(0, now - ts)
    tokens = math.min(capacity, tokens + (elapsed_ms / 1000.0) * rate)
end

if delta ~= nil and delta ~= 0 then
    tokens = math.max(0, math.min(capacity, tokens + delta))
end

redis.call('HSET', KEYS[1], 'tokens', string.format('%.6f', tokens), 'ts', string.format('%.0f', now))
local ttl_ms = math.max(1000, math.ceil((capacity / rate) * 1000.0) * 2)
redis.call('PEXPIRE', KEYS[1], ttl_ms)

return math.floor(tokens)
