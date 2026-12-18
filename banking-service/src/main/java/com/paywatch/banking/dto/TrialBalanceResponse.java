package com.paywatch.banking.dto;

import java.math.BigDecimal;

public record TrialBalanceResponse(BigDecimal totalDebits, BigDecimal totalCredits, boolean balanced) {
}
