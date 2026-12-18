package com.paywatch.banking.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.banking.common.CorrelationId;
import com.paywatch.banking.domain.Transfer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Writes events into outbox_events. Must run inside the business transaction, so both commit or neither does. */
@Component
public class OutboxWriter {

    public static final String AGGREGATE_TRANSFER = "Transfer";
    public static final String TRANSFER_COMPLETED = "TransferCompleted";

    private static final Logger log = LoggerFactory.getLogger(OutboxWriter.class);

    private final OutboxRepository outbox;
    private final ObjectMapper objectMapper;
    private final OutboxTracing tracing;

    public OutboxWriter(OutboxRepository outbox, ObjectMapper objectMapper, OutboxTracing tracing) {
        this.outbox = outbox;
        this.objectMapper = objectMapper;
        this.tracing = tracing;
    }

    public UUID transferCompleted(Transfer transfer, String currency) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            // Without a surrounding transaction the event could exist without the transfer (or the other way round)
            throw new IllegalStateException("outbox events must be written inside the business transaction");
        }
        UUID eventId = UUID.randomUUID();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId.toString());
        payload.put("transferId", transfer.getId());
        payload.put("fromAccount", transfer.getFromAccount());
        payload.put("toAccount", transfer.getToAccount());
        payload.put("amount", transfer.getAmount().toPlainString());   // string: money never goes through a double
        payload.put("currency", currency);
        payload.put("journalEntryId", transfer.getJournalEntryId());
        payload.put("correlationId", CorrelationId.current());
        payload.put("occurredAt", transfer.getCreatedAt().toString());

        // created_at = now, taken AFTER the account locks were acquired, so for one account it follows the
        // order in which transfers really happened (DB now() would be the transaction START time).
        outbox.insert(new OutboxEvent(eventId, AGGREGATE_TRANSFER, transfer.getId().toString(), TRANSFER_COMPLETED,
                transfer.getFromAccount(), toJson(payload), CorrelationId.current(),
                Instant.now().truncatedTo(ChronoUnit.MICROS), 0, tracing.currentTraceparent()));
        log.info("event=OUTBOX_EVENT_CREATED eventId={} eventType={} transferId={} partitionKey={}",
                eventId, TRANSFER_COMPLETED, transfer.getId(), transfer.getFromAccount());
        return eventId;
    }

    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialise outbox payload", e);
        }
    }
}
