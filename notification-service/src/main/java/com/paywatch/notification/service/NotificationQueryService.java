package com.paywatch.notification.service;

import com.paywatch.notification.domain.Notification;
import com.paywatch.notification.domain.NotificationStatus;
import com.paywatch.notification.repository.NotificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class NotificationQueryService {

    private static final int MAX_LIMIT = 200;

    private final NotificationRepository notifications;

    public NotificationQueryService(NotificationRepository notifications) {
        this.notifications = notifications;
    }

    @Transactional(readOnly = true)
    public List<Notification> forAccount(String account, NotificationStatus status, int limit) {
        return notifications.findByAccount(account, status, Math.min(Math.max(limit, 1), MAX_LIMIT));
    }
}
