package com.paywatch.notification.domain;

import java.time.Instant;
import java.util.UUID;

public record Notification(Long id, UUID eventId, String recipientAccount, NotificationType type,
                           String message, String status, String channel, Instant createdAt) {
}
