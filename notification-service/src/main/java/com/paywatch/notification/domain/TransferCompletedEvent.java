package com.paywatch.notification.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.UUID;

/** Payload of a TransferCompleted message written by banking-service's outbox. Unknown fields are ignored. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TransferCompletedEvent(UUID eventId, Long transferId, String fromAccount, String toAccount,
                                     BigDecimal amount, String currency, Long journalEntryId,
                                     String correlationId, String occurredAt) {
}
