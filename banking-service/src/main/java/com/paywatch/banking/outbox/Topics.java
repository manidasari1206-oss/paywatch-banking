package com.paywatch.banking.outbox;

public final class Topics {

    public static final String TRANSFERS_COMPLETED = "transfers.completed";
    public static final int TRANSFERS_COMPLETED_PARTITIONS = 3;

    private Topics() {
    }

    public static String forEventType(String eventType) {
        if (OutboxWriter.TRANSFER_COMPLETED.equals(eventType)) {
            return TRANSFERS_COMPLETED;
        }
        throw new IllegalArgumentException("no topic for event type " + eventType);
    }
}
