package com.paywatch.banking.outbox;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Plain SQL on purpose: the outbox is a small, explicit table and FOR UPDATE SKIP LOCKED is easier to
 * read as SQL than as JPA. JdbcTemplate joins the current Spring transaction automatically.
 */
@Repository
public class OutboxRepository {

    private static final int MAX_ERROR_LENGTH = 1000;

    private static final RowMapper<OutboxEvent> MAPPER = (rs, i) -> new OutboxEvent(
            rs.getObject("id", UUID.class),
            rs.getString("aggregate_type"),
            rs.getString("aggregate_id"),
            rs.getString("event_type"),
            rs.getString("partition_key"),
            rs.getString("payload"),
            rs.getString("correlation_id"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getInt("attempts"),
            rs.getString("traceparent"));

    private static final String COLUMNS =
            "id, aggregate_type, aggregate_id, event_type, partition_key, payload::text AS payload, "
                    + "correlation_id, created_at, attempts, traceparent";

    private final JdbcTemplate jdbc;

    public OutboxRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(OutboxEvent e) {
        jdbc.update("""
                INSERT INTO outbox_events
                    (id, aggregate_type, aggregate_id, event_type, partition_key, payload, correlation_id, created_at,
                     traceparent)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
                """,
                e.id(), e.aggregateType(), e.aggregateId(), e.eventType(), e.partitionKey(), e.payload(),
                e.correlationId(), Timestamp.from(e.createdAt()), e.traceparent());
    }

    /**
     * Locks up to {@code limit} unpublished rows, oldest first. SKIP LOCKED: rows another publisher
     * (another instance or thread) is already sending are skipped instead of waited for.
     */
    public List<OutboxEvent> lockNextBatch(int limit) {
        return jdbc.query("SELECT " + COLUMNS + """
                 FROM outbox_events
                WHERE published_at IS NULL
                ORDER BY created_at
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """, MAPPER, limit);
    }

    public void markPublished(UUID id) {
        jdbc.update("UPDATE outbox_events SET published_at = ?, last_error = NULL WHERE id = ?",
                Timestamp.from(Instant.now()), id);
    }

    public void markFailed(UUID id, String error) {
        String trimmed = error.length() <= MAX_ERROR_LENGTH ? error : error.substring(0, MAX_ERROR_LENGTH);
        jdbc.update("UPDATE outbox_events SET attempts = attempts + 1, last_error = ? WHERE id = ?", trimmed, id);
    }

    public long countUnpublished() {
        Long n = jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Long.class);
        return n == null ? 0 : n;
    }

    public List<OutboxEvent> findByAggregate(String aggregateType, String aggregateId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM outbox_events WHERE aggregate_type = ? AND aggregate_id = ?",
                MAPPER, aggregateType, aggregateId);
    }

    public List<OutboxEvent> findByPartitionKey(String partitionKey) {
        return jdbc.query("SELECT " + COLUMNS + " FROM outbox_events WHERE partition_key = ? ORDER BY created_at",
                MAPPER, partitionKey);
    }

    /** null = not published yet. */
    public Instant publishedAt(UUID id) {
        Timestamp ts = jdbc.queryForObject("SELECT published_at FROM outbox_events WHERE id = ?", Timestamp.class, id);
        return ts == null ? null : ts.toInstant();
    }
}
