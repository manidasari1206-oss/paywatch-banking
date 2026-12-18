package com.paywatch.banking.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record TransferRequest(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9-]{1,20}", message = "letters, digits and '-' only") String fromAccount,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9-]{1,20}", message = "letters, digits and '-' only") String toAccount,
        // Positive / 2-decimals is a business rule (checked and recorded by the service)
        @NotNull @Digits(integer = 17, fraction = 10) BigDecimal amount,
        @Size(max = 200) String note) {
}
