package com.paywatch.banking.dto;

import com.paywatch.banking.domain.Customer;

import java.time.Instant;

public record CustomerResponse(Long id, String fullName, String email, Instant createdAt) {

    public static CustomerResponse from(Customer c) {
        return new CustomerResponse(c.getId(), c.getFullName(), c.getEmail(), c.getCreatedAt());
    }
}
