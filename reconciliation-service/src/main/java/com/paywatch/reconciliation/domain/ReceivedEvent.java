package com.paywatch.reconciliation.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** A TransferCompleted event as received from Kafka. receivedAt is null until stored. */
public record ReceivedEvent(UUID eventId, long transferId, String fromAccount, String toAccount, BigDecimal amount,
                            Long journalEntryId, Instant occurredAt, Instant receivedAt,
                            int kafkaPartition, long kafkaOffset) {
}
