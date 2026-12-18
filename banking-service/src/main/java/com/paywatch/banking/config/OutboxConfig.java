package com.paywatch.banking.config;

import com.paywatch.banking.outbox.OutboxProperties;
import com.paywatch.banking.outbox.OutboxRepository;
import com.paywatch.banking.outbox.Topics;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxConfig {

    /** Created by Spring's KafkaAdmin at startup (and again by the publisher if Kafka was down then). */
    @Bean
    public NewTopic transfersCompletedTopic() {
        return TopicBuilder.name(Topics.TRANSFERS_COMPLETED)
                .partitions(Topics.TRANSFERS_COMPLETED_PARTITIONS)
                .replicas(1)   // single local broker
                .build();
    }

    /** /actuator/metrics/outbox.unpublished.count: how many events are waiting for Kafka. */
    @Bean
    public Gauge outboxUnpublishedGauge(MeterRegistry registry, OutboxRepository outbox) {
        return Gauge.builder("outbox.unpublished.count", outbox, repo -> {
                    try {
                        return repo.countUnpublished();
                    } catch (RuntimeException e) {
                        return Double.NaN;   // database down: report "unknown" rather than fail the scrape
                    }
                })
                .description("Outbox events not yet acknowledged by Kafka")
                .register(registry);
    }
}
