package com.paywatch.gateway.config;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ResilienceConfig {

    /**
     * Only an exception counts as a failure: connection refused, no answer in time. A normal HTTP answer, even a
     * 500 with its own explanation from banking-service, is passed through unchanged and never opens the breaker.
     */
    @Bean
    public Customizer<ReactiveResilience4JCircuitBreakerFactory> circuitBreakerSettings(GatewayProperties props) {
        GatewayProperties.CircuitBreaker s = props.circuitBreaker();
        return factory -> factory.configureDefault(id -> new Resilience4JConfigBuilder(id)
                .circuitBreakerConfig(CircuitBreakerConfig.custom()
                        .slidingWindowSize(s.slidingWindowSize())
                        .minimumNumberOfCalls(s.minimumCalls())
                        .failureRateThreshold(s.failureRateThreshold())
                        .waitDurationInOpenState(s.openStateDuration())
                        .permittedNumberOfCallsInHalfOpenState(s.halfOpenCalls())
                        .build())
                .timeLimiterConfig(TimeLimiterConfig.custom().timeoutDuration(s.timeLimit()).build())
                .build());
    }
}
