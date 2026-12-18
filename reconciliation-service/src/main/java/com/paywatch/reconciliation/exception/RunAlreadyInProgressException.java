package com.paywatch.reconciliation.exception;

public class RunAlreadyInProgressException extends RuntimeException {

    public RunAlreadyInProgressException() {
        super("A reconciliation run is already in progress");
    }
}
