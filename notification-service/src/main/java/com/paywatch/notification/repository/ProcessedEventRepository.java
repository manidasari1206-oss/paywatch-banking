package com.paywatch.notification.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class ProcessedEventRepository {

    private final JdbcTemplate jdbc;

    public ProcessedEventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Records the eventId. Returns false if it was already there (= duplicate delivery).
     * ON CONFLICT instead of catching the unique violation: in Postgres a failed statement would poison
     * the whole transaction. If another transaction inserts the same id at the same moment, this waits for it.
     */
    public boolean insertIfAbsent(UUID eventId) {
        return jdbc.update("INSERT INTO processed_events (event_id) VALUES (?) ON CONFLICT (event_id) DO NOTHING",
                eventId) == 1;
    }

    public boolean exists(UUID eventId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM processed_events WHERE event_id = ?", Integer.class, eventId);
        return n != null && n > 0;
    }
}
