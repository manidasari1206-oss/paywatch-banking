package com.paywatch.banking.security;

import com.paywatch.banking.domain.AppUser;
import com.paywatch.banking.domain.Role;
import com.paywatch.banking.repository.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * At startup: makes sure the admin and every existing customer can log in.
 * Passwords come from the environment (PAYWATCH_ADMIN_PASSWORD, PAYWATCH_DEMO_PASSWORD), never from SQL.
 * Idempotent: a user that already exists is never touched, so a changed password in .env does NOT change existing users.
 */
@Component
public class DemoUserSeeder implements ApplicationRunner {

    public static final String ADMIN_USERNAME = "admin";
    private static final Logger log = LoggerFactory.getLogger(DemoUserSeeder.class);

    private final AppUserRepository users;
    private final PasswordEncoder encoder;
    private final TransactionTemplate tx;
    private final String adminPassword;
    private final String demoPassword;

    public DemoUserSeeder(AppUserRepository users, PasswordEncoder encoder, TransactionTemplate tx,
                          @Value("${paywatch.seed.admin-password:}") String adminPassword,
                          @Value("${paywatch.seed.demo-password:}") String demoPassword) {
        this.users = users;
        this.encoder = encoder;
        this.tx = tx;
        this.adminPassword = adminPassword;
        this.demoPassword = demoPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        seed();
    }

    /** Returns how many users were created. */
    public int seed() {
        Integer created = tx.execute(status -> doSeed());
        int count = created == null ? 0 : created;
        log.info("event=DEMO_USERS_SEEDED count={}", count);
        return count;
    }

    private int doSeed() {
        int count = 0;
        if (!adminPassword.isBlank() && !users.existsByUsername(ADMIN_USERNAME)) {
            users.save(new AppUser(ADMIN_USERNAME, encoder.encode(adminPassword), Role.ADMIN, null));
            count++;
        } else if (adminPassword.isBlank() && !users.existsByUsername(ADMIN_USERNAME)) {
            log.warn("event=DEMO_USERS_SKIPPED what=admin reason=PAYWATCH_ADMIN_PASSWORD_not_set");
        }
        List<Object[]> missing = users.customersWithoutLogin();
        if (missing.isEmpty()) {
            return count;
        }
        if (demoPassword.isBlank()) {
            log.warn("event=DEMO_USERS_SKIPPED what=customers reason=PAYWATCH_DEMO_PASSWORD_not_set missing={}", missing.size());
            return count;
        }
        // One hash for all of them: hashing 300 customers one by one would delay the startup by half a minute
        String hash = encoder.encode(demoPassword);
        for (Object[] row : missing) {
            Long customerId = (Long) row[0];
            String email = ((String) row[1]).toLowerCase(java.util.Locale.ROOT);
            users.save(new AppUser(email, hash, Role.CUSTOMER, customerId));
            count++;
        }
        return count;
    }
}
