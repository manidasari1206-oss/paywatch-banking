package com.paywatch.banking.reconciliation;

import java.math.BigDecimal;
import java.util.List;

/**
 * INTERNAL (reconciliation-service only). Ledger totals plus, per customer account, the stored balance column
 * next to the balance recomputed from its journal lines (credits - debits: customer accounts are liabilities).
 */
public record LedgerSummaryResponse(BigDecimal totalDebits, BigDecimal totalCredits, boolean balanced,
                                    List<AccountLedger> accounts) {

    public record AccountLedger(String accountNumber, BigDecimal balance, BigDecimal ledgerBalance) {
    }
}
