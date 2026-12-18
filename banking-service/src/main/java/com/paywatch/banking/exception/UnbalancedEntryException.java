package com.paywatch.banking.exception;

/** A journal entry broke the double-entry rules. This is a programming error, not a user error. */
public class UnbalancedEntryException extends RuntimeException {

    public UnbalancedEntryException(String message) {
        super(message);
    }
}
