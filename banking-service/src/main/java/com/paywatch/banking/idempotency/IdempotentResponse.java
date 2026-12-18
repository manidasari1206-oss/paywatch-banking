package com.paywatch.banking.idempotency;

/** What the controller sends back: status, content type and the raw JSON body. */
public record IdempotentResponse(int httpStatus, String contentType, String body, Long transferId, boolean replay) {

    static IdempotentResponse fresh(StoredResult r) {
        return new IdempotentResponse(r.httpStatus(), r.contentType(), r.body(), r.transferId(), false);
    }

    static IdempotentResponse replay(StoredResult r) {
        return new IdempotentResponse(r.httpStatus(), r.contentType(), r.body(), r.transferId(), true);
    }
}
