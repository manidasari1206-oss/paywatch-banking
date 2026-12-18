package com.paywatch.banking.reconciliation;

import java.math.BigDecimal;
import java.time.Instant;

/** INTERNAL (reconciliation-service only). A COMPLETED transfer; completedAt = created_at (only completed rows have a journal entry). */
public record ReconTransferDto(Long id, String fromAccount, String toAccount, BigDecimal amount,
                               Long journalEntryId, Instant completedAt) {
}
