package com.paywatch.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * gateway.* settings that are read in Java. (Route targets and rate-limit numbers are read directly by the
 * route definitions in application.yml.)
 */
@ConfigurationProperties(prefix = "gateway")
public record GatewayProperties(@DefaultValue CircuitBreaker circuitBreaker, @DefaultValue Dns dns) {

    /** Circuit breaker of the banking route. */
    public record CircuitBreaker(
            @DefaultValue("10") int slidingWindowSize,           // look at the last 10 calls
            @DefaultValue("5") int minimumCalls,                 // ... but decide only after 5
            @DefaultValue("50") float failureRateThreshold,      // open when half of them failed
            @DefaultValue("10s") Duration openStateDuration,     // stay open this long, then probe
            @DefaultValue("3") int halfOpenCalls,                // probe calls
            @DefaultValue("50s") Duration timeLimit) {           // must be LONGER than the HTTP response timeout
    }

    /** Port used when a service name is resolved through DNS (lb://notification-service). */
    public record Dns(@DefaultValue("8082") int port) {
    }
}
