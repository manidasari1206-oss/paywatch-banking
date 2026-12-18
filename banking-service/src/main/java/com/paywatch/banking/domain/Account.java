package com.paywatch.banking.domain;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Entity
@Table(name = "accounts")
public class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_number", nullable = false, unique = true, updatable = false)
    private String accountNumber;

    @Column(name = "customer_id", nullable = false, updatable = false)
    private Long customerId;

    @Column(nullable = false, updatable = false)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccountStatus status = AccountStatus.ACTIVE;

    @Column(nullable = false)
    private BigDecimal balance = new BigDecimal("0.00");

    @Version
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);   // Postgres stores microseconds

    protected Account() {
    }

    public Account(String accountNumber, Long customerId, String currency) {
        this.accountNumber = accountNumber;
        this.customerId = customerId;
        this.currency = currency;
    }

    /** Money coming in (credit to a customer account). */
    public void credit(BigDecimal amount) {
        balance = balance.add(amount);
    }

    /** Money going out (debit to a customer account). Never allowed to go below zero. */
    public void debit(BigDecimal amount) {
        if (balance.compareTo(amount) < 0) {
            throw new IllegalStateException("debit would make balance negative for " + accountNumber);
        }
        balance = balance.subtract(amount);
    }

    public Long getId() { return id; }
    public String getAccountNumber() { return accountNumber; }
    public Long getCustomerId() { return customerId; }
    public String getCurrency() { return currency; }
    public AccountStatus getStatus() { return status; }
    public BigDecimal getBalance() { return balance; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
}
