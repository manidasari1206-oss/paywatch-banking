package com.paywatch.notification.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
@EnableConfigurationProperties(RateLimitProperties.class)
public class RateLimitConfig {

    /** The rate-limit window is the current epoch minute of this clock; tests replace it to move time forward. */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
