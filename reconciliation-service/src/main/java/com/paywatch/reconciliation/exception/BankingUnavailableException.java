package com.paywatch.reconciliation.exception;

/** banking-service could not be asked (down, timeout, 5xx, unreadable answer): the run must FAIL, not guess. */
public class BankingUnavailableException extends RuntimeException {

    public BankingUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
