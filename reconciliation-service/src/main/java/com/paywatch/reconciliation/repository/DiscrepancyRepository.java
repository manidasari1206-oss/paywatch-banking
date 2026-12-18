package com.paywatch.reconciliation.repository;

import com.paywatch.reconciliation.domain.Discrepancy;
import com.paywatch.reconciliation.domain.DiscrepancyStatus;
import com.paywatch.reconciliation.domain.DiscrepancyType;
import com.paywatch.reconciliation.domain.Finding;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

@Repository
public class DiscrepancyRepository {

    private static final RowMapper<Discrepancy> MAPPER = (rs, i) -> new Discrepancy(
            rs.getLong("id"),
            DiscrepancyType.valueOf(rs.getString("type")),
            rs.getString("discrepancy_key"),
            rs.getObject("transfer_id", Long.class),
            rs.getString("account"),
            rs.getString("expected"),
            rs.getString("actual"),
            rs.getString("details"),
            DiscrepancyStatus.valueOf(rs.getString("status")),
            rs.getLong("first_seen_run_id"),
            rs.getTimestamp("last_seen_at").toInstant(),
            rs.getTimestamp("resolved_at") == null ? null : rs.getTimestamp("resolved_at").toInstant());

    private final JdbcTemplate jdbc;

    public DiscrepancyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Discrepancy> findOpen() {
        return jdbc.query("SELECT * FROM discrepancies WHERE status = 'OPEN' ORDER BY id", MAPPER);
    }

    public long countOpen(DiscrepancyType type) {
        Long n = jdbc.queryForObject("SELECT count(*) FROM discrepancies WHERE status = 'OPEN' AND type = ?", Long.class, type.name());
        return n == null ? 0 : n;
    }

    public Discrepancy insert(Finding f, long runId, Instant now) {
        return jdbc.queryForObject("""
                INSERT INTO discrepancies (type, discrepancy_key, transfer_id, account, expected, actual, details,
                                           status, first_seen_run_id, last_seen_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?)
                RETURNING *
                """, MAPPER, f.type().name(), f.key(), f.transferId(), f.account(), cut(f.expected(), 200),
                cut(f.actual(), 200), cut(f.details(), 500), runId, Timestamp.from(now));
    }

    /** Still there on this run: refresh the values (they may have changed) and last_seen_at. */
    public void touch(long id, Finding f, Instant now) {
        jdbc.update("UPDATE discrepancies SET expected = ?, actual = ?, details = ?, last_seen_at = ? WHERE id = ?",
                cut(f.expected(), 200), cut(f.actual(), 200), cut(f.details(), 500), Timestamp.from(now), id);
    }

    public void resolve(long id, Instant now) {
        jdbc.update("UPDATE discrepancies SET status = 'RESOLVED', resolved_at = ? WHERE id = ? AND status = 'OPEN'",
                Timestamp.from(now), id);
    }

    /** status null = all. Newest first. */
    public List<Discrepancy> find(DiscrepancyStatus status, int limit) {
        if (status == null) {
            return jdbc.query("SELECT * FROM discrepancies ORDER BY id DESC LIMIT ?", MAPPER, limit);
        }
        return jdbc.query("SELECT * FROM discrepancies WHERE status = ? ORDER BY id DESC LIMIT ?", MAPPER, status.name(), limit);
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
