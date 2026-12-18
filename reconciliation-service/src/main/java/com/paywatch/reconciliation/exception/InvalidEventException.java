package com.paywatch.reconciliation.exception;

/** The message can never be processed (bad JSON, missing field, bad eventId). Retrying is pointless: straight to the DLT. */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(String message) {
        super(message);
    }

    public InvalidEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
