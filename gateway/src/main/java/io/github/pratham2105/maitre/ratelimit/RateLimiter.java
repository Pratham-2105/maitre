package io.github.pratham2105.maitre.ratelimit;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

@Service
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);
    private static final String KEY_PREFIX = "maitre:ratelimit:";

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> TOKEN_BUCKET =
            RedisScript.of(new ClassPathResource("ratelimit/token_bucket.lua"), List.class);

    public record Decision(boolean allowed, long retryAfterMillis) {
        static final Decision ALLOW = new Decision(true, 0);

        /** Retry-After is whole seconds; round up so clients never retry too early. */
        public long retryAfterSeconds() {
            return Math.max(1, (retryAfterMillis + 999) / 1000);
        }
    }

    private final StringRedisTemplate redis;
    private final RateLimitProperties properties;

    public RateLimiter(StringRedisTemplate redis, RateLimitProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    public Decision tryAcquire(long apiKeyId) {
        if (!properties.enabled()) {
            return Decision.ALLOW;
        }
        try {
            List<?> result = redis.execute(TOKEN_BUCKET, List.of(KEY_PREFIX + apiKeyId),
                    String.valueOf(properties.capacity()), String.valueOf(properties.refillPerSecond()), "1");
            boolean allowed = ((Number) result.get(0)).longValue() == 1;
            long retryAfterMillis = ((Number) result.get(1)).longValue();
            return new Decision(allowed, retryAfterMillis);
        } catch (DataAccessException e) {
            // Fail open: a few minutes without rate limiting beats refusing all inference while Redis is down.
            log.warn("Rate limiter unavailable, allowing request: {}", e.getMessage());
            return Decision.ALLOW;
        }
    }
}