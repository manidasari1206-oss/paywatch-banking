package com.paywatch.notification.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "notification.rate-limit")
public record RateLimitProperties(@DefaultValue("5") int maxPerMinute) {
}
