package com.paywatch.banking.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * outbox.publisher.* settings.
 * sendTimeoutMs must be LONGER than the producer's delivery.timeout.ms: then Kafka itself decides
 * success/failure before we stop waiting, and we never mark as failed a record Kafka later delivers.
 */
@ConfigurationProperties(prefix = "outbox.publisher")
public record OutboxProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("1000") long pollIntervalMs,
        @DefaultValue("50") int batchSize,
        @DefaultValue("15000") long sendTimeoutMs,
        @DefaultValue("30000") long maxBackoffMs) {
}
