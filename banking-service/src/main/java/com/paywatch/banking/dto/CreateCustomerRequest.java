package com.paywatch.banking.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Admin creates a customer together with their login. The email is the username. 72 = BCrypt's limit. */
public record CreateCustomerRequest(
        @JsonAlias("name") @NotBlank @Size(max = 120) String fullName,
        @NotBlank @Email @Size(max = 254) String email,
        @NotBlank @Size(min = 8, max = 72) String initialPassword) {
}
