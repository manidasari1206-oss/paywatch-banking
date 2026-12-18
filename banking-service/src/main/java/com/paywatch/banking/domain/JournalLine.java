package com.paywatch.banking.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;

/** One debit or credit against either a customer account or a GL account. Never updated or deleted. */
@Entity
@Immutable
@Table(name = "journal_lines")
public class JournalLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "journal_entry_id", nullable = false)
    private JournalEntry entry;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Direction direction;

    @Column(nullable = false)
    private BigDecimal amount;

    @Column(name = "account_id")
    private Long accountId;

    @Column(name = "gl_account_id")
    private Long glAccountId;

    protected JournalLine() {
    }

    JournalLine(JournalEntry entry, Direction direction, BigDecimal amount, Long accountId, Long glAccountId) {
        this.entry = entry;
        this.direction = direction;
        this.amount = amount;
        this.accountId = accountId;
        this.glAccountId = glAccountId;
    }

    public Long getId() { return id; }
    public JournalEntry getEntry() { return entry; }
    public Direction getDirection() { return direction; }
    public BigDecimal getAmount() { return amount; }
    public Long getAccountId() { return accountId; }
    public Long getGlAccountId() { return glAccountId; }
}
