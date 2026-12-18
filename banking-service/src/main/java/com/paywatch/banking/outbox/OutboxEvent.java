package com.paywatch.banking.outbox;

import java.time.Instant;
import java.util.UUID;

/** One row of outbox_events. payload is a JSON document as text. */
public record OutboxEvent(UUID id, String aggregateType, String aggregateId, String eventType,
                          String partitionKey, String payload, String correlationId,
                          Instant createdAt, int attempts, String traceparent) {
}
