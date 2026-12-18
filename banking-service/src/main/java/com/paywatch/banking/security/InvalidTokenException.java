package com.paywatch.banking.security;

/** The Bearer token is missing, malformed, tampered with or expired. The reason is for the log, not for the client. */
public class InvalidTokenException extends RuntimeException {

    private final String reason;

    public InvalidTokenException(String reason) {
        super(reason);
        this.reason = reason;
    }

    public String reason() { return reason; }
}
