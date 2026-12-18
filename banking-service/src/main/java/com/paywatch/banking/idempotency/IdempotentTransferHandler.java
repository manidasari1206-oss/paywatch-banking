package com.paywatch.banking.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.banking.common.CorrelationId;
import com.paywatch.banking.common.Idempotency;
import com.paywatch.banking.domain.Transfer;
import com.paywatch.banking.domain.TransferStatus;
import com.paywatch.banking.dto.TransferRequest;
import com.paywatch.banking.dto.TransferResponse;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.DuplicateIdempotencyKeyException;
import com.paywatch.banking.exception.Problems;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.metrics.TransferMetrics;
import com.paywatch.banking.repository.TransferRepository;
import com.paywatch.banking.service.TransferService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.Optional;

/**
 * POST /transfers with an Idempotency-Key:
 *  1. Redis SET NX claims the key (PROCESSING:{hash}, 30 s).
 *  2. Key already there: different hash -> 422, still PROCESSING -> 409, stored result -> replay it.
 *  3. Otherwise ask the DB (Redis may have been flushed), then run the transfer.
 *  4. COMPLETED / REJECTED -> store the response for 24 h. FAILED -> delete the key so the client can retry.
 * The unique index on transfers.idempotency_key is the last line of defence when Redis misses a duplicate.
 */
@Service
public class IdempotentTransferHandler {

    private static final Logger log = LoggerFactory.getLogger(IdempotentTransferHandler.class);
    private static final URI TRANSFERS_PATH = URI.create("/api/v1/transfers");

    private final TransferService transferService;
    private final TransferRepository transfers;
    private final IdempotencyStore store;
    private final ObjectMapper objectMapper;
    private final TransferMetrics metrics;

    public IdempotentTransferHandler(TransferService transferService, TransferRepository transfers,
                                     IdempotencyStore store, ObjectMapper objectMapper, TransferMetrics metrics) {
        this.transferService = transferService;
        this.transfers = transfers;
        this.store = store;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    public IdempotentResponse submit(String key, TransferRequest request) {
        String hash = RequestHash.of(request.fromAccount(), request.toAccount(), request.amount());
        MDC.put(Idempotency.MDC_KEY, key);
        try {
            IdempotencyStore.Claim claim = store.claim(key, hash);
            if (claim.outcome() == IdempotencyStore.Outcome.EXISTS) {
                IdempotentResponse answer = answerFromRedis(key, hash, claim.value());
                if (answer != null) {
                    return answer;
                }
            }
            // ACQUIRED, or Redis unavailable (the DB unique index protects us), or an unreadable value
            return process(key, hash, request);
        } finally {
            MDC.remove(Idempotency.MDC_KEY);
        }
    }

    /** Returns null only if the stored value is unreadable. */
    private IdempotentResponse answerFromRedis(String key, String hash, String value) {
        if (IdempotencyStore.isProcessing(value)) {
            if (value != null && !IdempotencyStore.processingHash(value).equals(hash)) {
                throw reused(key);
            }
            log.warn("event=IDEMPOTENCY_IN_PROGRESS idempotencyKey={}", key);
            throw new BusinessRejectionException(RejectReason.IDEMPOTENCY_IN_PROGRESS,
                    "A request with this Idempotency-Key is still being processed. Retry shortly.");
        }
        StoredResult stored = store.parse(value);
        if (stored == null) {
            return null;
        }
        if (!stored.hash().equals(hash)) {
            throw reused(key);
        }
        log.info("event=IDEMPOTENT_REPLAY idempotencyKey={} transferId={} status={} httpStatus={} source=redis",
                key, stored.transferId(), stored.status(), stored.httpStatus());
        metrics.replay();
        return IdempotentResponse.replay(stored);
    }

    private IdempotentResponse process(String key, String hash, TransferRequest request) {
        // Redis had nothing (new key, expired, flushed or down): the DB may still know this key
        Optional<Transfer> existing = transfers.findFirstByIdempotencyKeyAndStatusNot(key, TransferStatus.FAILED);
        if (existing.isPresent()) {
            return backstop(key, hash, existing.get(), "existing_row");
        }

        StoredResult result;
        try {
            result = completed(transferService.transfer(request, key, hash));
        } catch (BusinessRejectionException e) {
            result = rejected(e, hash);
        } catch (DuplicateIdempotencyKeyException e) {
            // A parallel request with this key committed first; our transaction rolled back
            Transfer winner = transfers.findFirstByIdempotencyKeyAndStatusNot(key, TransferStatus.FAILED)
                    .orElseThrow(() -> new IllegalStateException("unique index fired but no owning row found", e));
            return backstop(key, hash, winner, "unique_constraint");
        } catch (RuntimeException e) {
            store.release(key);
            log.info("event=IDEMPOTENCY_KEY_RELEASED idempotencyKey={} reason=transfer_failed", key);
            throw e;
        }
        remember(key, result);
        return IdempotentResponse.fresh(result);
    }

    private IdempotentResponse backstop(String key, String hash, Transfer row, String trigger) {
        StoredResult result = fromRow(row);
        log.warn("event=IDEMPOTENCY_DB_BACKSTOP idempotencyKey={} transferId={} status={} trigger={}",
                key, row.getId(), row.getStatus(), trigger);
        remember(key, result);   // put it back in Redis for the next retry
        if (!result.hash().equals(hash)) {
            throw reused(key);
        }
        log.info("event=IDEMPOTENT_REPLAY idempotencyKey={} transferId={} status={} httpStatus={} source=db",
                key, result.transferId(), result.status(), result.httpStatus());
        metrics.replay();
        return IdempotentResponse.replay(result);
    }

    private void remember(String key, StoredResult result) {
        if (store.storeResult(key, result)) {
            log.info("event=IDEMPOTENCY_KEY_STORED idempotencyKey={} transferId={} status={} httpStatus={} ttlSeconds={}",
                    key, result.transferId(), result.status(), result.httpStatus(),
                    IdempotencyStore.RESULT_TTL.toSeconds());
        }
    }

    private BusinessRejectionException reused(String key) {
        log.warn("event=IDEMPOTENCY_KEY_REUSED idempotencyKey={}", key);
        return new BusinessRejectionException(RejectReason.IDEMPOTENCY_KEY_REUSED,
                "This Idempotency-Key was already used with a different request (from, to or amount)");
    }

    // ---- building the stored responses ----

    private StoredResult completed(Transfer t) {
        return new StoredResult(t.getRequestHash(), t.getId(), TransferStatus.COMPLETED.name(),
                HttpStatus.CREATED.value(), MediaType.APPLICATION_JSON_VALUE, json(TransferResponse.from(t)));
    }

    private StoredResult rejected(BusinessRejectionException e, String hash) {
        ProblemDetail pd = Problems.rejection(e.getReason(), e.getMessage(), e.getTransferId(), CorrelationId.current());
        pd.setInstance(TRANSFERS_PATH);
        return new StoredResult(hash, e.getTransferId(), TransferStatus.REJECTED.name(),
                e.getReason().status().value(), MediaType.APPLICATION_PROBLEM_JSON_VALUE, json(pd));
    }

    /** Rebuilds the original response from the transfers row (failure_reason is "CODE: detail"). */
    private StoredResult fromRow(Transfer row) {
        if (row.getStatus() == TransferStatus.COMPLETED) {
            return completed(row);
        }
        String failure = row.getFailureReason();
        int sep = failure.indexOf(": ");
        RejectReason reason = RejectReason.valueOf(sep > 0 ? failure.substring(0, sep) : failure);
        String detail = sep > 0 ? failure.substring(sep + 2) : failure;
        ProblemDetail pd = Problems.rejection(reason, detail, row.getId(), row.getCorrelationId());
        pd.setInstance(TRANSFERS_PATH);
        return new StoredResult(row.getRequestHash(), row.getId(), TransferStatus.REJECTED.name(),
                reason.status().value(), MediaType.APPLICATION_PROBLEM_JSON_VALUE, json(pd));
    }

    private String json(Object body) {
        try {
            return objectMapper.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialise response", e);
        }
    }
}
