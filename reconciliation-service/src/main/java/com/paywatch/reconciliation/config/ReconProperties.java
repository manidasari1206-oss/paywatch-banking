package com.paywatch.reconciliation.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "recon")
public record ReconProperties(
        @DefaultValue("120") long graceSeconds,
        @DefaultValue("1") long minTransferId,
        @DefaultValue Retry retry,
        @DefaultValue Schedule schedule,
        @DefaultValue Banking banking) {

    /** Kafka consumer: retries after the first failure, then dead-letter. */
    public record Retry(@DefaultValue("3") int maxRetries, @DefaultValue("1000") long backoffMs) {
    }

    public record Schedule(@DefaultValue("true") boolean enabled, @DefaultValue("60000") long intervalMs) {
    }

    public record Banking(@DefaultValue("http://localhost:8081") String baseUrl,
                          @DefaultValue("2000") int connectTimeoutMs,
                          @DefaultValue("5000") int readTimeoutMs,
                          @DefaultValue("500") int pageSize) {
    }
}
