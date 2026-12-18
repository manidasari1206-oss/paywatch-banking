package com.paywatch.gateway.config;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Spring's RedisRateLimiter already FAILS OPEN: when Redis does not answer it allows the request (and logs an
 * ERROR with a stack trace for every one). This subclass only makes that visible the way notification-service
 * does: a counter and a throttled WARN line. It does not change the decision.
 * A failed check is recognisable by the "remaining tokens" header, which is -1 only in that case.
 */
public class FailOpenRedisRateLimiter extends RedisRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(FailOpenRedisRateLimiter.class);
    private static final long LOG_EVERY_MS = 10_000;

    private final Counter unavailable;
    private final AtomicLong lastLogged = new AtomicLong();

    public FailOpenRedisRateLimiter(int replenishRate, int burstCapacity, MeterRegistry meters) {
        super(replenishRate, burstCapacity);
        this.unavailable = Counter.builder("gateway.ratelimit.redis.unavailable")
                .description("Requests let through because the rate limiter could not reach Redis")
                .register(meters);
    }

    @Override
    public Mono<Response> isAllowed(String routeId, String id) {
        return super.isAllowed(routeId, id).doOnNext(response -> {
            if (response.isAllowed() && "-1".equals(response.getHeaders().get(REMAINING_HEADER))) {
                unavailable.increment();
                long now = System.currentTimeMillis();
                long last = lastLogged.get();
                if (now - last > LOG_EVERY_MS && lastLogged.compareAndSet(last, now)) {
                    log.warn("event=RATE_LIMIT_REDIS_UNAVAILABLE route={} action=allow", routeId);
                }
            }
        });
    }
}
