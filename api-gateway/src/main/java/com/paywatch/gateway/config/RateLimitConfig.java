package com.paywatch.gateway.config;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;

@Configuration
public class RateLimitConfig {

    /**
     * One counter per client IP AND per route. The route id is in the key on purpose: Spring's Redis limiter
     * names its keys after the resolver's answer only, so without it the strict POST /transfers limit and the
     * generous read limit would share (and corrupt) one counter.
     */
    @Bean
    public KeyResolver ipKeyResolver() {
        return exchange -> {
            Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
            InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
            String ip = remote == null || remote.getAddress() == null ? "unknown" : remote.getAddress().getHostAddress();
            return Mono.just((route == null ? "none" : route.getId()) + ":" + ip);
        };
    }

    /** POST /auth/login: a password can be guessed, so a small bucket per IP. */
    @Bean
    public RedisRateLimiter loginRateLimiter(
            @Value("${gateway.rate-limit.login.replenish-rate}") int replenishRate,
            @Value("${gateway.rate-limit.login.burst-capacity}") int burstCapacity, MeterRegistry meters) {
        return new FailOpenRedisRateLimiter(replenishRate, burstCapacity, meters);
    }

    /** POST /transfers: moves money, so a small bucket. */
    @Bean
    public RedisRateLimiter transfersRateLimiter(
            @Value("${gateway.rate-limit.transfers.replenish-rate}") int replenishRate,
            @Value("${gateway.rate-limit.transfers.burst-capacity}") int burstCapacity, MeterRegistry meters) {
        return new FailOpenRedisRateLimiter(replenishRate, burstCapacity, meters);
    }

    /**
     * Everything else: reads and the other writes. @Primary because Spring's RequestRateLimiter filter factory
     * needs exactly one default limiter; the routes in application.yml name theirs explicitly anyway.
     */
    @Bean
    @Primary
    public RedisRateLimiter readsRateLimiter(
            @Value("${gateway.rate-limit.reads.replenish-rate}") int replenishRate,
            @Value("${gateway.rate-limit.reads.burst-capacity}") int burstCapacity, MeterRegistry meters) {
        return new FailOpenRedisRateLimiter(replenishRate, burstCapacity, meters);
    }
}
