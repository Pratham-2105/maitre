# ADR 0002: Per-key token bucket in Redis, updated by a Lua script

- Status: accepted
- Date: 2026-12-18

## Context
One buggy client must not be able to fill every llama.cpp slot. Limits are per API key, must
allow short bursts, and must stay correct under concurrent requests (and, later, several
gateway instances).

## Options
1. **Fixed window** (`INCR` + expiry per minute). Simple, but allows twice the limit at a window boundary.
2. **Read then write from Java.** Two concurrent requests can both read "1 token left" and both pass.
3. **`WATCH`/`MULTI` optimistic locking.** Correct, but needs retry loops and more round trips.
4. **A library (Bucket4j).** Works, but adds a dependency and hides the part worth understanding.
5. **In-memory bucket.** Fast, but resets on restart and breaks with more than one instance.
6. **Token bucket in a Redis Lua script.** Redis runs a script as one uninterruptible step.

## Decision
Option 6. Per key, a hash `maitre:ratelimit:{keyId}` stores `tokens` and `ts`. The script reads
Redis `TIME`, refills by elapsed time (capped at capacity), takes one token if available, saves,
and sets an expiry for when the bucket would be full again. It returns allowed / retry-after in
milliseconds. Defaults: capacity 10, refill 0.5/s.

## Consequences
- Atomic without locks; correct across gateway instances; one round trip (`EVALSHA`).
- Redis's clock is the single time source, so gateway clocks can disagree without harm.
- Idle keys cost no memory (expiry); a missing key simply starts full.
- **Fail open:** if Redis is down or times out (500 ms), requests are allowed and a warning is
  logged. Availability of inference was judged more important than enforcing limits for a few minutes.
- Counts requests, not LLM tokens: output length isn't known until generation ends.
- The filter runs after authorization, so `401`/`403` never cost a token, and as a
  `OncePerRequestFilter` it charges a streaming request once, not again on the async dispatch.