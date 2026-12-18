package com.paywatch.banking.dto;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.AccountStatus;

import java.math.BigDecimal;
import java.time.Instant;

public record AccountResponse(String accountNumber, Long customerId, String currency,
                              AccountStatus status, BigDecimal balance, Instant createdAt) {

    public static AccountResponse from(Account a) {
        return new AccountResponse(a.getAccountNumber(), a.getCustomerId(), a.getCurrency(),
                a.getStatus(), a.getBalance(), a.getCreatedAt());
    }
}
