package com.paywatch.reconciliation.repository;

import com.paywatch.reconciliation.domain.ReconRun;
import com.paywatch.reconciliation.domain.RunStatus;
import com.paywatch.reconciliation.domain.RunTrigger;
import com.paywatch.reconciliation.exception.RunAlreadyInProgressException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public class ReconRunRepository {

    private static final RowMapper<ReconRun> MAPPER = (rs, i) -> new ReconRun(
            rs.getLong("id"),
            RunTrigger.valueOf(rs.getString("trigger")),
            rs.getTimestamp("started_at").toInstant(),
            rs.getTimestamp("finished_at") == null ? null : rs.getTimestamp("finished_at").toInstant(),
            RunStatus.valueOf(rs.getString("status")),
            rs.getObject("transfers_checked", Integer.class),
            rs.getObject("events_checked", Integer.class),
            rs.getObject("matched", Integer.class),
            rs.getObject("discrepancies_found", Integer.class),
            rs.getString("error"));

    private final JdbcTemplate jdbc;

    public ReconRunRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts a RUNNING run. The partial unique index allows only one RUNNING row: a second one is refused. */
    public long start(RunTrigger trigger, Instant now) {
        try {
            Long id = jdbc.queryForObject(
                    "INSERT INTO recon_runs (trigger, started_at, status) VALUES (?, ?, 'RUNNING') RETURNING id",
                    Long.class, trigger.name(), Timestamp.from(now));
            return id == null ? -1 : id;
        } catch (DuplicateKeyException e) {
            throw new RunAlreadyInProgressException();
        }
    }

    public void complete(long id, Instant now, int transfersChecked, int eventsChecked, int matched, int discrepanciesFound) {
        jdbc.update("""
                UPDATE recon_runs SET status = 'COMPLETED', finished_at = ?, transfers_checked = ?, events_checked = ?,
                       matched = ?, discrepancies_found = ?
                 WHERE id = ?
                """, Timestamp.from(now), transfersChecked, eventsChecked, matched, discrepanciesFound, id);
    }

    public void fail(long id, Instant now, String error) {
        jdbc.update("UPDATE recon_runs SET status = 'FAILED', finished_at = ?, error = ? WHERE id = ?",
                Timestamp.from(now), error, id);
    }

    /** A run left RUNNING by a crash would block all future runs: close it on startup. */
    public int failInterrupted(Instant now) {
        return jdbc.update("""
                UPDATE recon_runs SET status = 'FAILED', finished_at = ?, error = 'interrupted: service stopped during the run'
                 WHERE status = 'RUNNING'
                """, Timestamp.from(now));
    }

    public Optional<ReconRun> findById(long id) {
        return jdbc.query("SELECT * FROM recon_runs WHERE id = ?", MAPPER, id).stream().findFirst();
    }

    public List<ReconRun> findRecent(int limit) {
        return jdbc.query("SELECT * FROM recon_runs ORDER BY id DESC LIMIT ?", MAPPER, limit);
    }
}
