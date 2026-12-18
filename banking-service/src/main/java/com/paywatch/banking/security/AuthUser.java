package com.paywatch.banking.security;

import com.paywatch.banking.domain.Role;

/** Who is calling: the contents of a verified token. customerId is null for the admin. */
public record AuthUser(Long userId, Role role, Long customerId) {

    public boolean isAdmin() {
        return role == Role.ADMIN;
    }
}
