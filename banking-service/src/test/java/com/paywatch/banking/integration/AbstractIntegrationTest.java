package com.paywatch.banking.integration;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.dto.CreateCustomerRequest;
import com.paywatch.banking.service.AccountService;
import com.paywatch.banking.service.CustomerService;
import com.paywatch.banking.service.DepositService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Starts ONE real Postgres and ONE Redis (Testcontainers) shared by all integration tests; Flyway builds the schema,
 * so the tests exercise the real migrations, triggers and constraints.
 */
@SpringBootTest
abstract class AbstractIntegrationTest {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @Autowired
    protected CustomerService customers;
    @Autowired
    protected AccountService accountService;
    @Autowired
    protected DepositService deposits;

    /** A new customer with one USD account holding the given balance (funded by a real deposit). */
    protected Account newAccount(String balance) {
        var customer = customers.create(new CreateCustomerRequest("Test User", UUID.randomUUID() + "@test.local"));
        Account account = accountService.open(customer.getId(), "USD");
        if (new BigDecimal(balance).signum() > 0) {
            deposits.deposit(account.getAccountNumber(), new BigDecimal(balance), "seed");
        }
        return accountService.get(account.getAccountNumber());
    }

    protected BigDecimal balanceOf(Account account) {
        return accountService.get(account.getAccountNumber()).getBalance();
    }
}
