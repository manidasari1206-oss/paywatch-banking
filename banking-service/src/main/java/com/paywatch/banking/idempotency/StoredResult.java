package com.paywatch.banking.idempotency;

/** The final answer for one Idempotency-Key, exactly as the client first received it. Stored in Redis as JSON. */
public record StoredResult(String hash, Long transferId, String status, int httpStatus,
                           String contentType, String body) {
}
