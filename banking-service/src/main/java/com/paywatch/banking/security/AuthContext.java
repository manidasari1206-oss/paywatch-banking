package com.paywatch.banking.security;

import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/** The caller of the current request. Filled by JwtAuthFilter, read by AccessPolicy. One instance per request. */
@Component
@RequestScope
public class AuthContext {

    private AuthUser user;
    private String path = "-";

    void set(AuthUser user, String path) {
        this.user = user;
        this.path = path;
    }

    public AuthUser user() {
        if (user == null) {
            throw new IllegalStateException("This request was not authenticated");
        }
        return user;
    }

    public String path() {
        return path;
    }
}
