package com.paywatch.banking.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record DepositRequest(
        // The sign and decimal rules are business rules checked in the service; here we only bound the size.
        @NotNull @Digits(integer = 17, fraction = 10) BigDecimal amount,
        @Size(max = 150) String note) {
}
