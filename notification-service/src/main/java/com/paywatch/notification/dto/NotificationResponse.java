package com.paywatch.notification.dto;

import com.paywatch.notification.domain.Notification;
import com.paywatch.notification.domain.NotificationStatus;
import com.paywatch.notification.domain.NotificationType;

import java.time.Instant;
import java.util.UUID;

public record NotificationResponse(Long id, UUID eventId, String recipientAccount, NotificationType type,
                                   String message, NotificationStatus status, String channel, Instant createdAt) {

    public static NotificationResponse from(Notification n) {
        return new NotificationResponse(n.id(), n.eventId(), n.recipientAccount(), n.type(), n.message(),
                n.status(), n.channel(), n.createdAt());
    }
}
