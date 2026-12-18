package com.paywatch.reconciliation.repository;

import com.paywatch.reconciliation.domain.ReceivedEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

@Repository
public class ReceivedEventRepository {

    private static final RowMapper<ReceivedEvent> MAPPER = (rs, i) -> new ReceivedEvent(
            rs.getObject("event_id", UUID.class),
            rs.getLong("transfer_id"),
            rs.getString("from_account"),
            rs.getString("to_account"),
            rs.getBigDecimal("amount"),
            rs.getObject("journal_entry_id", Long.class),
            rs.getTimestamp("occurred_at") == null ? null : rs.getTimestamp("occurred_at").toInstant(),
            rs.getTimestamp("received_at").toInstant(),
            rs.getInt("kafka_partition"),
            rs.getLong("kafka_offset"));

    private final JdbcTemplate jdbc;

    public ReceivedEventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** false = this eventId was already stored (duplicate delivery). ON CONFLICT keeps the transaction usable. */
    public boolean insertIfAbsent(ReceivedEvent e) {
        return jdbc.update("""
                INSERT INTO received_events (event_id, transfer_id, from_account, to_account, amount, journal_entry_id,
                                             occurred_at, kafka_partition, kafka_offset)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (event_id) DO NOTHING
                """, e.eventId(), e.transferId(), e.fromAccount(), e.toAccount(), e.amount(), e.journalEntryId(),
                e.occurredAt() == null ? null : Timestamp.from(e.occurredAt()), e.kafkaPartition(), e.kafkaOffset()) == 1;
    }

    public List<ReceivedEvent> findFromTransferId(long minTransferId) {
        return jdbc.query("SELECT * FROM received_events WHERE transfer_id >= ? ORDER BY transfer_id, received_at",
                MAPPER, minTransferId);
    }

    public int countByEventId(UUID eventId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM received_events WHERE event_id = ?", Integer.class, eventId);
        return n == null ? 0 : n;
    }
}
