-- Token bucket, run atomically by Redis (no other command interleaves with a script).
-- KEYS[1] = bucket key; ARGV[1] = capacity; ARGV[2] = refill per second; ARGV[3] = cost of this request.
-- Returns {allowed (1 or 0), retry_after_ms}.

local capacity = tonumber(ARGV[1])
local refill_per_sec = tonumber(ARGV[2])
local cost = tonumber(ARGV[3])

-- Redis's clock, not the caller's: several gateway instances could disagree on the time.
local t = redis.call('TIME')
local now = tonumber(t[1]) + tonumber(t[2]) / 1000000

local bucket = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(bucket[1])
local ts = tonumber(bucket[2])
if tokens == nil then
    tokens = capacity
    ts = now
end

local elapsed = math.max(0, now - ts)
tokens = math.min(capacity, tokens + elapsed * refill_per_sec)

local allowed = 0
local retry_after_ms = 0
if tokens >= cost then
    tokens = tokens - cost
    allowed = 1
else
    retry_after_ms = math.ceil((cost - tokens) / refill_per_sec * 1000)
end

redis.call('HSET', KEYS[1], 'tokens', tokens, 'ts', now)
-- Once the bucket would be full again, the key is pointless: a missing key also starts full.
local ttl_ms = math.ceil((capacity - tokens) / refill_per_sec * 1000) + 1000
redis.call('PEXPIRE', KEYS[1], ttl_ms)

return {allowed, retry_after_ms}