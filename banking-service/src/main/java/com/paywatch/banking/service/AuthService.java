package com.paywatch.banking.service;

import com.paywatch.banking.domain.AppUser;
import com.paywatch.banking.domain.Role;
import com.paywatch.banking.dto.LoginResponse;
import com.paywatch.banking.exception.BusinessRejectionException;
import com.paywatch.banking.exception.RejectReason;
import com.paywatch.banking.repository.AppUserRepository;
import com.paywatch.banking.repository.CustomerRepository;
import com.paywatch.banking.security.AuthUser;
import com.paywatch.banking.security.JwtService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Optional;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    static final String FAILED_MESSAGE = "Invalid username or password";

    private final AppUserRepository users;
    private final CustomerRepository customers;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    /** Checked when the user does not exist, so "no such user" takes as long as "wrong password". */
    private final String dummyHash;

    public AuthService(AppUserRepository users, CustomerRepository customers, PasswordEncoder encoder, JwtService jwt) {
        this.users = users;
        this.customers = customers;
        this.encoder = encoder;
        this.jwt = jwt;
        this.dummyHash = encoder.encode("not-a-real-password");
    }

    @Transactional(readOnly = true)
    public LoginResponse login(String username, String password) {
        String name = username.trim().toLowerCase(Locale.ROOT);
        Optional<AppUser> found = users.findByUsername(name);
        boolean passwordOk = encoder.matches(password, found.map(AppUser::getPasswordHash).orElse(dummyHash));
        if (found.isEmpty() || !passwordOk) {
            // Same exception, same text, same work for both cases: nothing tells the caller which one it was
            log.warn("event=LOGIN_FAILED username={}", forLog(name));
            throw new BusinessRejectionException(RejectReason.INVALID_CREDENTIALS, FAILED_MESSAGE);
        }
        AppUser user = found.get();
        String token = jwt.issue(new AuthUser(user.getId(), user.getRole(), user.getCustomerId()));
        String displayName = user.getRole() == Role.ADMIN ? "Admin"
                : customers.findById(user.getCustomerId()).map(c -> c.getFullName()).orElse(user.getUsername());
        log.info("event=LOGIN_SUCCESS userId={} role={}", user.getId(), user.getRole());
        return new LoginResponse(token, "Bearer", jwt.ttlSeconds(), user.getRole(), user.getCustomerId(), displayName);
    }

    /** The username comes from the client: keep it to one short, harmless line before it is logged. */
    private static String forLog(String username) {
        String safe = username.replaceAll("[^A-Za-z0-9@._+-]", "?");
        return safe.length() > 100 ? safe.substring(0, 100) : safe;
    }
}
