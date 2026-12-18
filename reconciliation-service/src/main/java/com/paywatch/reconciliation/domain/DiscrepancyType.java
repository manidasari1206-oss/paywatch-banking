package com.paywatch.reconciliation.domain;

public enum DiscrepancyType {
    /** COMPLETED transfer in banking, but no event received. */
    MISSING_EVENT,
    /** Event received, but banking has no COMPLETED transfer with that id. */
    PHANTOM_EVENT,
    /** Event and transfer disagree on amount, accounts or journalEntryId. */
    MISMATCH,
    /** Total debits != total credits in banking's ledger. */
    UNBALANCED_LEDGER,
    /** An account's balance column != the sum of its journal lines. */
    BALANCE_DRIFT
}
