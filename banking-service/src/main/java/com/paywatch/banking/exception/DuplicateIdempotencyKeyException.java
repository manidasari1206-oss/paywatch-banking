package com.paywatch.banking.exception;

/** The database unique index on transfers.idempotency_key refused a second row for the same key. */
public class DuplicateIdempotencyKeyException extends RuntimeException {

    public DuplicateIdempotencyKeyException(String idempotencyKey, Throwable cause) {
        super("transfer with Idempotency-Key " + idempotencyKey + " already exists", cause);
    }

    /** True if the throwable (or any cause) is the violation of our idempotency unique index. */
    public static boolean isCausedBy(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c.getMessage() != null && c.getMessage().contains("ux_transfers_idempotency_key")) {
                return true;
            }
        }
        return false;
    }
}
