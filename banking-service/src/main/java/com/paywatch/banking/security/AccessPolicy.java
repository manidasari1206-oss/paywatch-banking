package com.paywatch.banking.security;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.RejectReason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Who may do what. The controllers call this before they touch any data:
 * the ADMIN may do everything, a CUSTOMER only what belongs to their own customer id.
 */
@Component
public class AccessPolicy {

    private static final Logger log = LoggerFactory.getLogger(AccessPolicy.class);

    private final AuthContext context;

    public AccessPolicy(AuthContext context) {
        this.context = context;
    }

    public AuthUser user() {
        return context.user();
    }

    public void requireAdmin() {
        if (!user().isAdmin()) {
            throw deny("admin_only");
        }
    }

    /** The customer itself, or the admin. */
    public void requireCustomer(Long customerId) {
        if (!mayAccessCustomer(customerId)) {
            throw deny("not_your_customer");
        }
    }

    public void requireAccount(Account account) {
        if (!ownsOrAdmin(account)) {
            throw deny("not_your_account");
        }
    }

    public boolean mayAccessCustomer(Long customerId) {
        AuthUser u = user();
        return u.isAdmin() || (u.customerId() != null && u.customerId().equals(customerId));
    }

    public boolean ownsOrAdmin(Account account) {
        return mayAccessCustomer(account.getCustomerId());
    }

    public BusinessRejectionException deny(String reason) {
        AuthUser u = user();
        log.warn("event=ACCESS_DENIED userId={} role={} path={} reason={}", u.userId(), u.role(), context.path(), reason);
        return new BusinessRejectionException(RejectReason.ACCESS_DENIED, "You are not allowed to do this.");
    }
}
