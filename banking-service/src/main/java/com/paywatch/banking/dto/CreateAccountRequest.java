package com.paywatch.banking.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.math.BigDecimal;

/** initialDeposit is optional and admin-only: it is posted as a normal cash deposit (DR Cash, CR the new account). */
public record CreateAccountRequest(
        @NotBlank @Pattern(regexp = "[A-Z]{3}", message = "must be a 3-letter ISO code such as USD") String currency,
        BigDecimal initialDeposit) {

    public CreateAccountRequest(String currency) {
        this(currency, null);
    }
}
