package com.paywatch.banking.service;

import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.repository.TransferRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * Saves REJECTED / FAILED attempts in their own transaction (REQUIRES_NEW), so the record is
 * committed no matter what happened to the transfer's transaction.
 */
@Component
public class TransferAttemptRecorder {

    private final TransferRepository transfers;

    public TransferAttemptRecorder(TransferRepository transfers) {
        this.transfers = transfers;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Transfer recordRejected(String from, String to, BigDecimal amount, String note, String reason,
                                   String idempotencyKey, String requestHash) {
        return transfers.save(Transfer.rejected(from, to, amount, note, reason).withIdempotency(idempotencyKey, requestHash));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Transfer recordFailed(String from, String to, BigDecimal amount, String note, String reason,
                                 String idempotencyKey, String requestHash) {
        return transfers.save(Transfer.failed(from, to, amount, note, reason).withIdempotency(idempotencyKey, requestHash));
    }
}
