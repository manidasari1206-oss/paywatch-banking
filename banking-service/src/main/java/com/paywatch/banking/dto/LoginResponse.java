package com.paywatch.banking.dto;

import com.paywatch.banking.domain.Role;

public record LoginResponse(String token, String tokenType, long expiresInSeconds, Role role, Long customerId,
                            String displayName) {
}
