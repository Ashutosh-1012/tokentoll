-- Atomic monthly token budget increment script.
-- Seeds the Redis key from PostgreSQL if evicted/missing before incrementing,
-- so monthly totals never silently reset across Redis restarts.
--
-- KEYS[1] : budget:{tenantId}:{yyyyMM}
-- ARGV[1] : seed_value from PostgreSQL (used only when key does not yet exist)
-- ARGV[2] : delta_tokens to add (integer >= 0)
-- ARGV[3] : ttl_seconds (e.g. 45 days)
--
-- Returns: updated monthly token usage

local seed        = math.floor(tonumber(ARGV[1]) or 0)
local delta       = math.floor(tonumber(ARGV[2]) or 0)
local ttl_seconds = math.max(60, math.floor(tonumber(ARGV[3]) or 3888000))

if redis.call('EXISTS', KEYS[1]) == 0 then
    redis.call('SET', KEYS[1], string.format('%.0f', seed), 'EX', ttl_seconds)
end

local updated = tonumber(redis.call('GET', KEYS[1])) or 0
if delta ~= 0 then
    updated = redis.call('INCRBY', KEYS[1], delta)
end

redis.call('EXPIRE', KEYS[1], ttl_seconds)
return updated
