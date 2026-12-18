package com.paywatch.banking.reconciliation;

import com.paywatch.banking.dto.PageResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/** INTERNAL, read-only queries for reconciliation-service. Plain SQL: nothing here touches the JPA entities. */
@Service
public class ReconciliationReadService {

    private final JdbcTemplate jdbc;

    public ReconciliationReadService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** COMPLETED transfers with from <= completedAt < to (either bound optional), ordered by id. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)   // count and page from one snapshot
    public PageResponse<ReconTransferDto> completedTransfers(Instant from, Instant to, int page, int size) {
        Timestamp f = Timestamp.from(from != null ? from : Instant.EPOCH);
        Timestamp t = Timestamp.from(to != null ? to : Instant.parse("9999-01-01T00:00:00Z"));
        Long total = jdbc.queryForObject("""
                SELECT count(*) FROM transfers
                 WHERE status = 'COMPLETED' AND created_at >= ? AND created_at < ?
                """, Long.class, f, t);
        List<ReconTransferDto> rows = jdbc.query("""
                SELECT id, from_account, to_account, amount, journal_entry_id, created_at FROM transfers
                 WHERE status = 'COMPLETED' AND created_at >= ? AND created_at < ?
                 ORDER BY id
                 LIMIT ? OFFSET ?
                """, (rs, i) -> new ReconTransferDto(rs.getLong("id"), rs.getString("from_account"),
                        rs.getString("to_account"), rs.getBigDecimal("amount"), rs.getLong("journal_entry_id"),
                        rs.getTimestamp("created_at").toInstant()),
                f, t, size, (long) page * size);
        long n = total == null ? 0 : total;
        return new PageResponse<>(rows, page, size, n, (int) ((n + size - 1) / size));
    }

    /** Totals and per-account figures from ONE snapshot, so concurrent transfers cannot fake a drift. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public LedgerSummaryResponse ledgerSummary() {
        var totals = jdbc.queryForMap("""
                SELECT coalesce(sum(amount) FILTER (WHERE direction = 'DEBIT'), 0)  AS debits,
                       coalesce(sum(amount) FILTER (WHERE direction = 'CREDIT'), 0) AS credits
                  FROM journal_lines
                """);
        List<LedgerSummaryResponse.AccountLedger> accounts = jdbc.query("""
                SELECT a.account_number, a.balance,
                       coalesce(sum(CASE WHEN l.direction = 'CREDIT' THEN l.amount ELSE -l.amount END), 0) AS ledger_balance
                  FROM accounts a
                  LEFT JOIN journal_lines l ON l.account_id = a.id
                 GROUP BY a.id, a.account_number, a.balance
                 ORDER BY a.account_number
                """, (rs, i) -> new LedgerSummaryResponse.AccountLedger(rs.getString("account_number"),
                        money(rs.getBigDecimal("balance")), money(rs.getBigDecimal("ledger_balance"))));
        BigDecimal debits = money((BigDecimal) totals.get("debits"));
        BigDecimal credits = money((BigDecimal) totals.get("credits"));
        return new LedgerSummaryResponse(debits, credits, debits.compareTo(credits) == 0, accounts);
    }

    private static BigDecimal money(BigDecimal v) {
        return v.setScale(2, RoundingMode.UNNECESSARY);
    }
}
