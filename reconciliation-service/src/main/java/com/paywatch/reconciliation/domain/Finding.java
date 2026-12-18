package com.paywatch.reconciliation.domain;

/**
 * One problem found by a run (not yet stored). key identifies WHAT is wrong, so the same problem found on the
 * next run updates the existing OPEN discrepancy instead of creating a second one.
 */
public record Finding(DiscrepancyType type, String key, Long transferId, String account,
                      String expected, String actual, String details) {

    public static Finding forTransfer(DiscrepancyType type, long transferId, String account,
                                      String expected, String actual, String details) {
        return new Finding(type, type + ":transfer:" + transferId, transferId, account, expected, actual, details);
    }

    public static Finding forAccount(DiscrepancyType type, String account, String expected, String actual, String details) {
        return new Finding(type, type + ":account:" + account, null, account, expected, actual, details);
    }

    public static Finding forLedger(DiscrepancyType type, String expected, String actual, String details) {
        return new Finding(type, type.name(), null, null, expected, actual, details);
    }
}
