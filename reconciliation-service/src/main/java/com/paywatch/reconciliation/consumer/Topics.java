package com.paywatch.reconciliation.consumer;

public final class Topics {

    public static final String TRANSFERS_COMPLETED = "transfers.completed";
    public static final String TRANSFERS_COMPLETED_DLT = "transfers.completed.DLT";
    public static final int PARTITIONS = 3;   // same as banking-service; the DLT needs at least as many

    private Topics() {
    }
}
