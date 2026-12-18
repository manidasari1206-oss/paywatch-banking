package com.paywatch.reconciliation.banking;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

/** banking-service GET /api/v1/reconciliation/ledger-summary. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LedgerSummary(BigDecimal totalDebits, BigDecimal totalCredits, List<AccountLedger> accounts) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AccountLedger(String accountNumber, BigDecimal balance, BigDecimal ledgerBalance) {
    }
}
