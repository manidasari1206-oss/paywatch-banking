package com.paywatch.reconciliation.consumer;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.reconciliation.domain.ReceivedEvent;
import com.paywatch.reconciliation.exception.InvalidEventException;
import com.paywatch.reconciliation.repository.ReceivedEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;

/**
 * Stores one TransferCompleted event, idempotently by eventId. When handle() returns, the insert has COMMITTED,
 * so the caller may acknowledge the offset.
 */
@Service
public class ReceivedEventHandler {

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Payload(UUID eventId, Long transferId, String fromAccount, String toAccount, BigDecimal amount,
                   Long journalEntryId, String occurredAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(ReceivedEventHandler.class);

    private final ReceivedEventRepository events;
    private final TransactionTemplate tx;
    private final ObjectMapper objectMapper;
    private final Counter duplicates;

    public ReceivedEventHandler(ReceivedEventRepository events, TransactionTemplate tx, ObjectMapper objectMapper,
                                MeterRegistry metrics) {
        this.events = events;
        this.tx = tx;
        this.objectMapper = objectMapper;
        this.duplicates = Counter.builder("recon.events.duplicate")
                .description("Redelivered events skipped because their eventId was already stored").register(metrics);
    }

    /** @return true if stored, false if it was a duplicate. */
    public boolean handle(ConsumerRecord<String, String> record) {
        ReceivedEvent event = parse(record);
        Boolean stored = tx.execute(status -> events.insertIfAbsent(event));   // committed when execute() returns
        if (!Boolean.TRUE.equals(stored)) {
            duplicates.increment();
            log.info("event=DUPLICATE_EVENT_SKIPPED eventId={} transferId={}", event.eventId(), event.transferId());
            return false;
        }
        log.info("event=RECON_EVENT_STORED eventId={} transferId={} amount={} partition={} offset={}",
                event.eventId(), event.transferId(), event.amount().toPlainString(), record.partition(), record.offset());
        return true;
    }

    private ReceivedEvent parse(ConsumerRecord<String, String> record) {
        String payload = record.value();
        if (payload == null || payload.isBlank()) {
            throw new InvalidEventException("message has no payload");
        }
        Payload p;
        try {
            p = objectMapper.readValue(payload, Payload.class);
        } catch (JsonProcessingException e) {
            throw new InvalidEventException("payload is not valid JSON for TransferCompleted", e);
        }
        UUID eventId = p.eventId();
        String header = EventHeaders.get(record, EventHeaders.EVENT_ID);
        if (header != null) {
            try {
                UUID headerId = UUID.fromString(header);
                if (eventId != null && !eventId.equals(headerId)) {
                    throw new InvalidEventException("eventId in header and payload differ");
                }
                eventId = headerId;
            } catch (IllegalArgumentException e) {
                throw new InvalidEventException("eventId header is not a UUID", e);
            }
        }
        if (eventId == null || p.transferId() == null || blank(p.fromAccount()) || blank(p.toAccount()) || p.amount() == null) {
            throw new InvalidEventException("payload misses eventId, transferId, fromAccount, toAccount or amount");
        }
        Instant occurredAt = null;
        if (p.occurredAt() != null) {
            try {
                occurredAt = Instant.parse(p.occurredAt());
            } catch (DateTimeParseException e) {
                throw new InvalidEventException("occurredAt is not an ISO instant", e);
            }
        }
        return new ReceivedEvent(eventId, p.transferId(), p.fromAccount(), p.toAccount(), p.amount(), p.journalEntryId(),
                occurredAt, null, record.partition(), record.offset());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
