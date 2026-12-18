package com.paywatch.notification.ratelimit;

import com.paywatch.notification.config.RateLimitProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

/**
 * Fixed-window counter in Redis: at most maxPerMinute alerts per recipient account per minute.
 * Key rate:notif:{account}:{epoch minute}, INCR, and EXPIRE 60 on the first hit so old windows disappear.
 * Fails OPEN: if Redis is down or slow, the alert is allowed. Redis must never break message processing.
 */
@Component
public class NotificationRateLimiter {

    /** count = value after INCR, or -1 when Redis could not be asked. */
    public record Decision(boolean allowed, long count, int limit, boolean redisAvailable) {
    }

    private static final Logger log = LoggerFactory.getLogger(NotificationRateLimiter.class);
    private static final Duration WINDOW = Duration.ofSeconds(60);

    private final StringRedisTemplate redis;
    private final RateLimitProperties props;
    private final Clock clock;

    public NotificationRateLimiter(StringRedisTemplate redis, RateLimitProperties props, Clock clock) {
        this.redis = redis;
        this.props = props;
        this.clock = clock;
    }

    public static String key(String account, long epochMinute) {
        return "rate:notif:" + account + ":" + epochMinute;
    }

    public long currentEpochMinute() {
        return clock.instant().getEpochSecond() / 60;
    }

    public Decision tryAcquire(String account) {
        int limit = props.maxPerMinute();
        String key = key(account, currentEpochMinute());
        try {
            Long count = redis.opsForValue().increment(key);
            if (count == null) {
                throw new IllegalStateException("INCR returned no value");
            }
            if (count == 1) {
                redis.expire(key, WINDOW);
            }
            return new Decision(count <= limit, count, limit, true);
        } catch (RuntimeException e) {
            log.warn("event=RATE_LIMIT_REDIS_UNAVAILABLE account={} key={} action=ALLOW error=\"{}\"",
                    account, key, e.getClass().getSimpleName() + ": " + e.getMessage());
            return new Decision(true, -1, limit, false);
        }
    }
}
