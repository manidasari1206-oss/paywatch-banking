package com.paywatch.banking.outbox;

import com.paywatch.banking.common.CorrelationId;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Every poll: lock the oldest unpublished rows, send them one by one, wait for Kafka's ack, mark published.
 * On the first failure the batch stops (so later events for the same key can't overtake the failed one),
 * the row gets attempts+1 and last_error, and the publisher backs off. It never throws.
 */
@Component
@ConditionalOnProperty(prefix = "outbox.publisher", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    private static final long BASE_BACKOFF_MS = 1000;

    private final OutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final KafkaAdmin kafkaAdmin;
    private final TransactionTemplate tx;
    private final OutboxProperties props;
    private final OutboxTracing tracing;

    // Only touched by the single scheduler thread
    private int consecutiveFailures;
    private long pausedUntil;
    private boolean topicsReady;

    public OutboxPublisher(OutboxRepository outbox, KafkaTemplate<String, String> kafka, KafkaAdmin kafkaAdmin,
                           TransactionTemplate tx, OutboxProperties props, OutboxTracing tracing) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.kafkaAdmin = kafkaAdmin;
        this.tx = tx;
        this.props = props;
        this.tracing = tracing;
    }

    @Scheduled(fixedDelayString = "${outbox.publisher.poll-interval-ms:1000}", initialDelay = 1000)
    public void publishPending() {
        if (System.currentTimeMillis() < pausedUntil) {
            return;
        }
        try {
            // If the app started while Kafka was down, the topic was not created yet. Create it (3 partitions)
            // before the first send, otherwise the broker could auto-create it with 1 partition.
            if (!topicsReady) {
                topicsReady = kafkaAdmin.initialize();
                if (!topicsReady) {
                    backOff("topic setup failed");
                    return;
                }
            }
            Boolean ok = tx.execute(status -> publishBatch());
            if (Boolean.TRUE.equals(ok)) {
                consecutiveFailures = 0;
            } else {
                backOff("send failed");
            }
        } catch (Exception e) {
            // e.g. database down: never let the scheduler thread die
            log.warn("event=OUTBOX_PUBLISHER_ERROR error={}", describe(e));
            backOff("publisher error");
        }
    }

    /** Returns false if a send failed. Runs in one transaction, which holds the row locks while sending. */
    private boolean publishBatch() {
        List<OutboxEvent> batch = outbox.lockNextBatch(props.batchSize());
        for (OutboxEvent event : batch) {
            MDC.put(CorrelationId.MDC_KEY, event.correlationId() == null ? "-" : event.correlationId());
            Span span = tracing.startPublishSpan(event);   // null for rows without a trace
            try (Tracer.SpanInScope ignored = tracing.makeCurrent(span)) {
                RecordMetadata meta = send(event);
                outbox.markPublished(event.id());
                log.info("event=OUTBOX_PUBLISHED eventId={} eventType={} topic={} partition={} offset={} key={} attempts={}",
                        event.id(), event.eventType(), meta.topic(), meta.partition(), meta.offset(),
                        event.partitionKey(), event.attempts());
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                if (span != null) {
                    span.error(e);   // failed attempts show up in the transfer's trace
                }
                outbox.markFailed(event.id(), describe(e));
                log.warn("event=OUTBOX_PUBLISH_FAILED eventId={} eventType={} key={} attempts={} error={}",
                        event.id(), event.eventType(), event.partitionKey(), event.attempts() + 1, describe(e));
                return false;
            } finally {
                if (span != null) {
                    span.end();
                }
                MDC.remove(CorrelationId.MDC_KEY);
            }
        }
        return true;
    }

    private RecordMetadata send(OutboxEvent event) throws Exception {
        ProducerRecord<String, String> record =
                new ProducerRecord<>(Topics.forEventType(event.eventType()), event.partitionKey(), event.payload());
        record.headers().add("eventId", bytes(event.id().toString()));
        record.headers().add("eventType", bytes(event.eventType()));
        if (event.correlationId() != null) {
            record.headers().add("correlationId", bytes(event.correlationId()));
        }
        try {
            // Wait for the broker ack (acks=all): only then is it safe to set published_at
            return kafka.send(record).get(props.sendTimeoutMs(), TimeUnit.MILLISECONDS).getRecordMetadata();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
    }

    private void backOff(String reason) {
        consecutiveFailures++;
        long delay = Math.min(props.maxBackoffMs(), BASE_BACKOFF_MS << Math.min(consecutiveFailures - 1, 20));
        pausedUntil = System.currentTimeMillis() + delay;
        log.warn("event=OUTBOX_PUBLISHER_BACKOFF reason=\"{}\" consecutiveFailures={} backoffMs={}",
                reason, consecutiveFailures, delay);
    }

    private static String describe(Throwable e) {
        return e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
