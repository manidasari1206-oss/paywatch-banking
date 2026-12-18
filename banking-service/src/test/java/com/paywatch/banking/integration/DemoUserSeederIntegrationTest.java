package com.paywatch.banking.integration;

import com.paywatch.banking.domain.Customer;
import com.paywatch.banking.repository.AppUserRepository;
import com.paywatch.banking.repository.CustomerRepository;
import com.paywatch.banking.security.DemoUserSeeder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The startup runner: creates the admin and a login for every customer without one, and never touches existing users. */
@AutoConfigureMockMvc
@TestPropertySource(properties = {"paywatch.seed.admin-password=admin-test-pw-1", "paywatch.seed.demo-password=demo-test-pw-1"})
class DemoUserSeederIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    DemoUserSeeder seeder;
    @Autowired
    CustomerRepository customerRepository;
    @Autowired
    AppUserRepository users;
    @Autowired
    MockMvc mvc;

    @Test
    void seedsMissingUsersOnceAndNeverOverwritesExistingOnes() throws Exception {
        String email = "legacy-" + UUID.randomUUID() + "@test.local";
        customerRepository.save(new Customer("Legacy Customer", email));   // an old customer: no login yet
        assertThat(users.existsByUsername(email)).isFalse();

        assertThat(seeder.seed()).isGreaterThanOrEqualTo(1);
        assertThat(users.existsByUsername(email)).isTrue();
        assertThat(users.existsByUsername("admin")).isTrue();
        assertThat(login(email, "demo-test-pw-1")).isEqualTo(200);
        assertThat(login("admin", "admin-test-pw-1")).isEqualTo(200);
        assertThat(login("admin", "demo-test-pw-1")).isEqualTo(401);

        String hashBefore = users.findByUsername(email).orElseThrow().getPasswordHash();
        assertThat(seeder.seed()).isZero();   // nothing left to create
        assertThat(users.findByUsername(email).orElseThrow().getPasswordHash()).isEqualTo(hashBefore);
    }

    private int login(String username, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password)))
                .andReturn().getResponse().getStatus();
    }
}
