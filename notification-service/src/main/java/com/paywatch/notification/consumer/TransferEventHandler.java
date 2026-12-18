package com.paywatch.notification.consumer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.notification.domain.Notification;
import com.paywatch.notification.domain.NotificationStatus;
import com.paywatch.notification.domain.TransferCompletedEvent;
import com.paywatch.notification.exception.InvalidEventException;
import com.paywatch.notification.service.NotificationProcessor;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Turns one Kafka message into notifications: parse and validate, run the database transaction
 * (NotificationProcessor), and only then log what happened. Deliberately NOT transactional itself: when this
 * method returns normally the transaction has committed, and the caller may acknowledge the offset.
 */
@Service
public class TransferEventHandler {

    private static final Logger log = LoggerFactory.getLogger(TransferEventHandler.class);

    private final NotificationProcessor processor;
    private final ObjectMapper objectMapper;
    private final Counter processedCounter;
    private final Counter duplicateCounter;
    private final Counter sentCounter;
    private final Counter suppressedCounter;

    public TransferEventHandler(NotificationProcessor processor, ObjectMapper objectMapper, MeterRegistry metrics) {
        this.processor = processor;
        this.objectMapper = objectMapper;
        this.processedCounter = Counter.builder("notification.events.processed")
                .description("Events turned into notifications").register(metrics);
        this.duplicateCounter = Counter.builder("notification.events.duplicate")
                .description("Redelivered events skipped because their eventId was already processed").register(metrics);
        // Counted after the DB commit (here, not in the processor), so a rolled-back and retried event is not counted twice
        this.sentCounter = notifications(metrics, NotificationStatus.SENT);
        this.suppressedCounter = notifications(metrics, NotificationStatus.SUPPRESSED);
    }

    private static Counter notifications(MeterRegistry metrics, NotificationStatus status) {
        return Counter.builder("notifications").tag("status", status.name())
                .description("Notifications saved, by status").register(metrics);
    }

    /** @return true if the event was new, false if it was a duplicate (skipped). */
    public boolean handle(String eventIdHeader, String payload) {
        TransferCompletedEvent event = parse(eventIdHeader, payload);

        NotificationProcessor.Result result = processor.process(event);   // one DB transaction, committed on return

        if (result.duplicate()) {
            duplicateCounter.increment();
            log.info("event=DUPLICATE_EVENT_SKIPPED eventId={} transferId={}", event.eventId(), event.transferId());
            return false;
        }
        for (NotificationProcessor.Saved s : result.saved()) {
            Notification n = s.notification();
            if (n.status() == NotificationStatus.SUPPRESSED) {
                // Over the limit: recorded, not sent. Not an error, so no retry and no dead-letter.
                log.info("event=NOTIFICATION_SUPPRESSED notificationId={} eventId={} account={} type={} count={} limit={}",
                        n.id(), n.eventId(), n.recipientAccount(), n.type(), s.decision().count(), s.decision().limit());
                suppressedCounter.increment();
            } else {
                // "Sending" is simulated: the log line below is the notification
                log.info("event=NOTIFICATION_SAVED notificationId={} eventId={} recipient={} type={} channel={} status={} message=\"{}\"",
                        n.id(), n.eventId(), n.recipientAccount(), n.type(), n.channel(), n.status(), n.message());
                sentCounter.increment();
            }
        }
        processedCounter.increment();
        return true;
    }

    private TransferCompletedEvent parse(String eventIdHeader, String payload) {
        if (payload == null || payload.isBlank()) {
            throw new InvalidEventException("message has no payload");
        }
        TransferCompletedEvent e;
        try {
            e = objectMapper.readValue(payload, TransferCompletedEvent.class);
        } catch (JsonProcessingException ex) {
            throw new InvalidEventException("payload is not valid JSON for TransferCompleted", ex);
        }
        UUID headerId = null;
        if (eventIdHeader != null) {
            try {
                headerId = UUID.fromString(eventIdHeader);
            } catch (IllegalArgumentException ex) {
                throw new InvalidEventException("eventId header is not a UUID", ex);
            }
        }
        UUID eventId = headerId != null ? headerId : e.eventId();
        if (eventId == null) {
            throw new InvalidEventException("message has no eventId (header or payload)");
        }
        if (e.eventId() != null && headerId != null && !e.eventId().equals(headerId)) {
            throw new InvalidEventException("eventId in header and payload differ");
        }
        if (isBlank(e.fromAccount()) || isBlank(e.toAccount()) || e.amount() == null || isBlank(e.currency())) {
            throw new InvalidEventException("payload misses fromAccount, toAccount, amount or currency");
        }
        return new TransferCompletedEvent(eventId, e.transferId(), e.fromAccount(), e.toAccount(), e.amount(),
                e.currency(), e.journalEntryId(), e.correlationId(), e.occurredAt());
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
