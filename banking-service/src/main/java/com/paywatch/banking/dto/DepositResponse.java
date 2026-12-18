package com.paywatch.banking.dto;

import java.math.BigDecimal;

public record DepositResponse(Long journalEntryId, String accountNumber, BigDecimal amount, BigDecimal balanceAfter) {
}
