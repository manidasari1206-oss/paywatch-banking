package com.paywatch.banking.domain;

import com.paywatch.banking.common.CorrelationId;
import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;

/** One transfer attempt, whatever its outcome. */
@Entity
@Table(name = "transfers")
public class Transfer {

    private static final int REASON_MAX = 300;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "from_account", nullable = false)
    private String fromAccount;

    @Column(name = "to_account", nullable = false)
    private String toAccount;

    private BigDecimal amount;

    private String note;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransferStatus status;

    @Column(name = "failure_reason")
    private String failureReason;

    @Column(name = "correlation_id")
    private String correlationId;

    @Column(name = "journal_entry_id")
    private Long journalEntryId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    protected Transfer() {
    }

    private Transfer(String from, String to, BigDecimal amount, String note, TransferStatus status) {
        this.fromAccount = from;
        this.toAccount = to;
        // A rejected request may carry an amount that cannot be stored (e.g. 3 decimals): keep it null then.
        this.amount = (amount != null && amount.scale() <= 2 && amount.precision() - amount.scale() <= 17)
                ? amount.setScale(2) : null;
        this.note = note;
        this.status = status;
        this.correlationId = CorrelationId.current();
    }

    public static Transfer completed(String from, String to, BigDecimal amount, String note, Long journalEntryId) {
        Transfer t = new Transfer(from, to, amount, note, TransferStatus.COMPLETED);
        t.journalEntryId = journalEntryId;
        return t;
    }

    public static Transfer rejected(String from, String to, BigDecimal amount, String note, String reason) {
        Transfer t = new Transfer(from, to, amount, note, TransferStatus.REJECTED);
        t.failureReason = abbreviate(reason);
        return t;
    }

    public static Transfer failed(String from, String to, BigDecimal amount, String note, String reason) {
        Transfer t = new Transfer(from, to, amount, note, TransferStatus.FAILED);
        t.failureReason = abbreviate(reason);
        return t;
    }

    private static String abbreviate(String s) {
        return s.length() <= REASON_MAX ? s : s.substring(0, REASON_MAX);
    }

    public Long getId() { return id; }
    public String getFromAccount() { return fromAccount; }
    public String getToAccount() { return toAccount; }
    public BigDecimal getAmount() { return amount; }
    public String getNote() { return note; }
    public TransferStatus getStatus() { return status; }
    public String getFailureReason() { return failureReason; }
    public String getCorrelationId() { return correlationId; }
    public Long getJournalEntryId() { return journalEntryId; }
    public Instant getCreatedAt() { return createdAt; }
}
