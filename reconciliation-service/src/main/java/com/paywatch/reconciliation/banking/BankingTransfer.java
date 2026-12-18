package com.paywatch.reconciliation.banking;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;

/** One row of banking-service GET /api/v1/reconciliation/transfers. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BankingTransfer(long id, String fromAccount, String toAccount, BigDecimal amount,
                              Long journalEntryId, Instant completedAt) {
}
