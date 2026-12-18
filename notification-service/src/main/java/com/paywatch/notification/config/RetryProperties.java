package com.paywatch.notification.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "notification.retry")
public record RetryProperties(@DefaultValue("3") int maxRetries, @DefaultValue("1000") long backoffMs) {
}
