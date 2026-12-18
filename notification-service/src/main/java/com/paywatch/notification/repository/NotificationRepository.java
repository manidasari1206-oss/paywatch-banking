package com.paywatch.notification.repository;

import com.paywatch.notification.domain.Notification;
import com.paywatch.notification.domain.NotificationType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public class NotificationRepository {

    private static final RowMapper<Notification> MAPPER = (rs, i) -> new Notification(
            rs.getLong("id"),
            rs.getObject("event_id", UUID.class),
            rs.getString("recipient_account"),
            NotificationType.valueOf(rs.getString("type")),
            rs.getString("message"),
            rs.getString("status"),
            rs.getString("channel"),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcTemplate jdbc;

    public NotificationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Status SENT and channel LOG: sending is simulated by a log line, see TransferEventHandler. */
    public Notification insert(UUID eventId, String recipientAccount, NotificationType type, String message) {
        return jdbc.queryForObject("""
                INSERT INTO notifications (event_id, recipient_account, type, message, status, channel)
                VALUES (?, ?, ?, ?, 'SENT', 'LOG')
                RETURNING id, event_id, recipient_account, type, message, status, channel, created_at
                """, MAPPER, eventId, recipientAccount, type.name(), message);
    }

    public List<Notification> findByAccount(String account, int limit) {
        return jdbc.query("""
                SELECT id, event_id, recipient_account, type, message, status, channel, created_at
                  FROM notifications
                 WHERE recipient_account = ?
                 ORDER BY created_at DESC, id DESC
                 LIMIT ?
                """, MAPPER, account, limit);
    }

    public List<Notification> findByEvent(UUID eventId) {
        return jdbc.query("""
                SELECT id, event_id, recipient_account, type, message, status, channel, created_at
                  FROM notifications WHERE event_id = ? ORDER BY id
                """, MAPPER, eventId);
    }
}
