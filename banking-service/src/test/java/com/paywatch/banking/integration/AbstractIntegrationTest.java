package com.paywatch.banking.integration;

import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.Role;
import com.paywatch.banking.security.AuthUser;
import com.paywatch.banking.security.JwtService;
import com.paywatch.banking.dto.CreateCustomerRequest;
import com.paywatch.banking.service.AccountService;
import com.paywatch.banking.service.CustomerService;
import com.paywatch.banking.service.DepositService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Starts ONE real Postgres, ONE Redis and ONE Kafka (Testcontainers) shared by all integration tests; Flyway builds the schema,
 * so the tests exercise the real migrations, triggers and constraints.
 */
@SpringBootTest
// Spring Boot tests switch tracing off. On here for every context: any of their publishers may send a row.
// Nothing is exported, because no OTLP endpoint is configured in tests.
@AutoConfigureObservability
abstract class AbstractIntegrationTest {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);

    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:3.8.0");

    static {
        POSTGRES.start();
        REDIS.start();
        KAFKA.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        // Short timeouts and back-off so the "Kafka is down" test runs in seconds, not minutes
        registry.add("spring.kafka.producer.properties.delivery.timeout.ms", () -> "3000");
        registry.add("spring.kafka.producer.properties.request.timeout.ms", () -> "2000");
        registry.add("spring.kafka.producer.properties.max.block.ms", () -> "2000");
        registry.add("outbox.publisher.send-timeout-ms", () -> "8000");
        registry.add("outbox.publisher.poll-interval-ms", () -> "200");
        registry.add("outbox.publisher.max-backoff-ms", () -> "1000");
    }

    @Autowired
    protected CustomerService customers;
    @Autowired
    protected AccountService accountService;
    @Autowired
    protected DepositService deposits;
    @Autowired
    protected JwtService jwtService;

    protected static final String TEST_PASSWORD = "test-password-1";

    /** "Bearer <token>" of the admin. */
    protected String adminBearer() {
        return "Bearer " + jwtService.issue(new AuthUser(0L, Role.ADMIN, null));
    }

    /** "Bearer <token>" of a customer (the user id is not checked by the endpoints, only role and customerId). */
    protected String customerBearer(Long customerId) {
        return "Bearer " + jwtService.issue(new AuthUser(customerId, Role.CUSTOMER, customerId));
    }

    /** A new customer with one USD account holding the given balance (funded by a real deposit). */
    protected Account newAccount(String balance) {
        var customer = customers.create(new CreateCustomerRequest("Test User", UUID.randomUUID() + "@test.local", TEST_PASSWORD));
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
