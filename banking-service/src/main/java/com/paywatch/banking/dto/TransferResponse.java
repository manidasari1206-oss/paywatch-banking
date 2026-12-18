package com.paywatch.banking.dto;

import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.domain.TransferStatus;

import java.math.BigDecimal;
import java.time.Instant;

public record TransferResponse(Long id, String fromAccount, String toAccount, BigDecimal amount, String note,
                               TransferStatus status, String failureReason, Long journalEntryId,
                               String correlationId, Instant createdAt) {

    public static TransferResponse from(Transfer t) {
        return new TransferResponse(t.getId(), t.getFromAccount(), t.getToAccount(), t.getAmount(), t.getNote(),
                t.getStatus(), t.getFailureReason(), t.getJournalEntryId(), t.getCorrelationId(), t.getCreatedAt());
    }
}
