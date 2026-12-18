package com.paywatch.banking.service;

import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.DuplicateIdempotencyKeyException;
import com.paywatch.banking.exception.OperationFailedException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.logging.TransactionEventLogger;
import com.paywatch.banking.metrics.TransferMetrics;
import com.paywatch.banking.repository.TransferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * Entry point for transfers. Deliberately NOT transactional: the transaction lives in
 * TransferProcessor, so by the time we get an exception here it has already rolled back and we
 * can record the attempt and log the outcome safely.
 */
@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);

    private final TransferProcessor processor;
    private final TransferAttemptRecorder recorder;
    private final TransferRepository transfers;
    private final TransactionEventLogger txEvents;
    private final TransferMetrics metrics;

    public TransferService(TransferProcessor processor, TransferAttemptRecorder recorder,
                           TransferRepository transfers, TransactionEventLogger txEvents, TransferMetrics metrics) {
        this.processor = processor;
        this.recorder = recorder;
        this.transfers = transfers;
        this.txEvents = txEvents;
        this.metrics = metrics;
    }

    /** Transfer without an idempotency key (used by tests and internal callers). */
    public Transfer transfer(TransferRequest request) {
        return transfer(request, null, null);
    }

    /**
     * @throws DuplicateIdempotencyKeyException if another row already owns the key (everything was rolled back)
     */
    public Transfer transfer(TransferRequest request, String idempotencyKey, String requestHash) {
        String from = request.fromAccount();
        String to = request.toAccount();
        BigDecimal amount = request.amount();
        long start = System.nanoTime();

        log.info("event=TRANSFER_REQUESTED from={} to={} amount={} idempotencyKey={}",
                from, to, amount.toPlainString(), idempotencyKey);
        txEvents.log("TRANSFER_REQUESTED", from, to, amount, "REQUESTED", null, null);
        try {
            Transfer done = processor.process(from, to, amount, request.note(), idempotencyKey, requestHash);
            metrics.completed();
            long ms = elapsedMs(start);
            log.info("event=TRANSFER_COMPLETED transferId={} journalEntryId={} durationMs={}",
                    done.getId(), done.getJournalEntryId(), ms);
            txEvents.log("TRANSFER_COMPLETED", from, to, done.getAmount(), "COMPLETED", null, ms);
            return done;

        } catch (BusinessRejectionException e) {
            metrics.rejected();
            long ms = elapsedMs(start);
            String reason = e.getReason() + ": " + e.getMessage();
            Long attemptId = saveAttempt(true, request, reason, idempotencyKey, requestHash);
            e.setTransferId(attemptId);
            log.warn("event=TRANSFER_REJECTED transferId={} from={} to={} amount={} reason={}",
                    attemptId, from, to, amount.toPlainString(), reason);
            txEvents.log("TRANSFER_REJECTED", from, to, amount, "REJECTED", reason, ms);
            throw e;

        } catch (DuplicateIdempotencyKeyException e) {
            throw logDuplicate(e, from, to, amount, start);

        } catch (RuntimeException e) {
            if (DuplicateIdempotencyKeyException.isCausedBy(e)) {
                // Not a failure: an identical request already owns the key. Our transaction rolled back.
                throw logDuplicate(new DuplicateIdempotencyKeyException(idempotencyKey, e), from, to, amount, start);
            }
            metrics.failed();
            long ms = elapsedMs(start);
            String reason = "INTERNAL_ERROR: " + e.getClass().getSimpleName();
            Long attemptId = saveAttempt(false, request, reason, idempotencyKey, requestHash);
            log.error("event=TRANSFER_FAILED transferId={} from={} to={} amount={} transactionRolledBack=true",
                    attemptId, from, to, amount.toPlainString(), e);
            txEvents.log("TRANSFER_FAILED", from, to, amount, "FAILED", reason, ms);
            throw new OperationFailedException("Transfer failed and was rolled back", attemptId, e);
        }
    }

    public Transfer get(Long id) {
        return transfers.findById(id).orElseThrow(() ->
                new BusinessRejectionException(RejectReason.TRANSFER_NOT_FOUND, "Transfer " + id + " not found"));
    }

    private DuplicateIdempotencyKeyException logDuplicate(DuplicateIdempotencyKeyException e, String from, String to,
                                                          BigDecimal amount, long start) {
        long ms = elapsedMs(start);
        log.warn("event=TRANSFER_DUPLICATE_KEY from={} to={} amount={} transactionRolledBack=true",
                from, to, amount.toPlainString());
        txEvents.log("TRANSFER_DUPLICATE_KEY", from, to, amount, "DUPLICATE", "IDEMPOTENCY_KEY_ALREADY_USED", ms);
        return e;
    }

    /**
     * Saves the attempt row. If that fails we log it but still report the original problem,
     * except for a duplicate idempotency key, which the caller must know about.
     */
    private Long saveAttempt(boolean rejected, TransferRequest r, String reason, String key, String hash) {
        try {
            Transfer saved = rejected
                    ? recorder.recordRejected(r.fromAccount(), r.toAccount(), r.amount(), r.note(), reason, key, hash)
                    : recorder.recordFailed(r.fromAccount(), r.toAccount(), r.amount(), r.note(), reason, key, hash);
            return saved.getId();
        } catch (RuntimeException recordingError) {
            if (DuplicateIdempotencyKeyException.isCausedBy(recordingError)) {
                throw new DuplicateIdempotencyKeyException(key, recordingError);
            }
            log.error("event=TRANSFER_ATTEMPT_NOT_RECORDED reason={}", recordingError.toString());
            return null;
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
