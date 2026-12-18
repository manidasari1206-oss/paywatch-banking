package com.paywatch.banking.exception;

/** An unexpected failure. The transaction was rolled back; the cause was already logged with its stack trace. */
public class OperationFailedException extends RuntimeException {

    private final Long transferId;   // the saved FAILED attempt, if any

    public OperationFailedException(String message, Long transferId, Throwable cause) {
        super(message, cause);
        this.transferId = transferId;
    }

    public Long getTransferId() { return transferId; }
}
