package com.paywatch.notification.config;

import com.paywatch.notification.consumer.EventHeaders;
import com.paywatch.notification.consumer.Topics;
import com.paywatch.notification.exception.InvalidEventException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.RetryListener;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
@EnableConfigurationProperties(RetryProperties.class)
public class KafkaConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaConfig.class);

    @Bean
    public NewTopic transfersCompletedTopic() {
        return TopicBuilder.name(Topics.TRANSFERS_COMPLETED).partitions(Topics.PARTITIONS).replicas(1).build();
    }

    /** A dead-lettered record goes to the SAME partition number, so the DLT needs as many partitions as the source. */
    @Bean
    public NewTopic transfersCompletedDltTopic() {
        return TopicBuilder.name(Topics.TRANSFERS_COMPLETED_DLT).partitions(Topics.PARTITIONS).replicas(1).build();
    }

    /**
     * Failure policy: a failing record is retried (max-retries times, backoff-ms apart), then published to
     * transfers.completed.DLT, and its offset is committed so the next messages are not blocked.
     * Invalid messages (InvalidEventException) skip the retries and go straight to the DLT.
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate, RetryProperties retry,
                                                  MeterRegistry metrics) {
        DeadLetterPublishingRecoverer toDlt = new DeadLetterPublishingRecoverer(kafkaTemplate);
        Counter deadLettered = Counter.builder("dead.lettered.events")
                .description("Records published to the dead-letter topic").register(metrics);

        ConsumerRecordRecoverer recoverer = (record, ex) -> {
            toDlt.accept(record, ex);   // returns only after Kafka acknowledged the DLT record
            deadLettered.increment();
            EventHeaders.runWith(record, () -> log.error(
                    "event=EVENT_DEAD_LETTERED topic={} partition={} offset={} eventId={} dlt={} reason=\"{}\"",
                    record.topic(), record.partition(), record.offset(), EventHeaders.get(record, EventHeaders.EVENT_ID),
                    Topics.TRANSFERS_COMPLETED_DLT, describe(ex)));
        };

        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, new FixedBackOff(retry.backoffMs(), retry.maxRetries()));
        handler.addNotRetryableExceptions(InvalidEventException.class);
        handler.setCommitRecovered(true);   // after the dead-letter, commit the offset so later messages flow
        handler.setRetryListeners(new RetryListener() {
            @Override
            public void failedDelivery(ConsumerRecord<?, ?> record, Exception ex, int deliveryAttempt) {
                // Delivery attempt maxRetries+1 is the last one: no retry follows it, only the dead-letter
                if (deliveryAttempt <= retry.maxRetries() && !isInvalid(ex)) {
                    EventHeaders.runWith(record, () -> log.warn(
                            "event=EVENT_RETRY topic={} partition={} offset={} eventId={} retry={}/{} backoffMs={} reason=\"{}\"",
                            record.topic(), record.partition(), record.offset(), EventHeaders.get(record, EventHeaders.EVENT_ID),
                            deliveryAttempt, retry.maxRetries(), retry.backoffMs(), describe(ex)));
                }
            }
        });
        return handler;
    }

    private static boolean isInvalid(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof InvalidEventException) {
                return true;
            }
        }
        return false;
    }

    private static String describe(Throwable ex) {
        Throwable root = ex;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String text = root.getClass().getSimpleName() + (root.getMessage() == null ? "" : ": " + root.getMessage());
        return text.length() > 300 ? text.substring(0, 300) : text;
    }
}
