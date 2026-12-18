package com.paywatch.banking.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** One balanced posting. Append-only: @Immutable here, plus triggers in the database. */
@Entity
@Immutable
@Table(name = "journal_entries")
public class JournalEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false)
    private EntryType entryType;

    @Column(nullable = false)
    private String description;

    @Column(name = "correlation_id")
    private String correlationId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);   // Postgres stores microseconds

    @OneToMany(mappedBy = "entry", cascade = CascadeType.PERSIST)
    private List<JournalLine> lines = new ArrayList<>();

    protected JournalEntry() {
    }

    public JournalEntry(EntryType entryType, String description, String correlationId) {
        this.entryType = entryType;
        this.description = description;
        this.correlationId = correlationId;
    }

    void addLine(JournalLine line) {
        lines.add(line);
    }

    public JournalEntry withLine(Direction direction, BigDecimal amount, Long accountId, Long glAccountId) {
        addLine(new JournalLine(this, direction, amount, accountId, glAccountId));
        return this;
    }

    public BigDecimal totalDebits() {
        return total(Direction.DEBIT);
    }

    public BigDecimal totalCredits() {
        return total(Direction.CREDIT);
    }

    private BigDecimal total(Direction direction) {
        return lines.stream()
                .filter(l -> l.getDirection() == direction)
                .map(JournalLine::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public Long getId() { return id; }
    public EntryType getEntryType() { return entryType; }
    public String getDescription() { return description; }
    public String getCorrelationId() { return correlationId; }
    public Instant getCreatedAt() { return createdAt; }
    public List<JournalLine> getLines() { return lines; }
}
