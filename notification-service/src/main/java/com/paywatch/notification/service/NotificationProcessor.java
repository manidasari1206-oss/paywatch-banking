package com.paywatch.notification.service;

import com.paywatch.notification.domain.Notification;
import com.paywatch.notification.domain.NotificationType;
import com.paywatch.notification.domain.TransferCompletedEvent;
import com.paywatch.notification.repository.NotificationRepository;
import com.paywatch.notification.repository.ProcessedEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * The database part of handling one event, in ONE transaction: remember the eventId, then save the
 * debit and credit notifications. All of it commits together, or none of it does.
 * The Kafka offset is committed by the caller only after this method has returned (= after the DB commit).
 */
@Service
public class NotificationProcessor {

    /** duplicate = true: the eventId was already processed, nothing was written. */
    public record Result(boolean duplicate, List<Notification> saved) {
    }

    private final ProcessedEventRepository processedEvents;
    private final NotificationRepository notifications;

    public NotificationProcessor(ProcessedEventRepository processedEvents, NotificationRepository notifications) {
        this.processedEvents = processedEvents;
        this.notifications = notifications;
    }

    @Transactional
    public Result process(TransferCompletedEvent e) {
        if (!processedEvents.insertIfAbsent(e.eventId())) {
            return new Result(true, List.of());
        }
        Notification debit = notifications.insert(e.eventId(), e.fromAccount(), NotificationType.DEBIT,
                "Debit alert: " + e.amount().toPlainString() + " " + e.currency() + " sent from " + e.fromAccount()
                        + " to " + e.toAccount() + " (transfer " + e.transferId() + ")");
        Notification credit = notifications.insert(e.eventId(), e.toAccount(), NotificationType.CREDIT,
                "Credit alert: " + e.amount().toPlainString() + " " + e.currency() + " received in " + e.toAccount()
                        + " from " + e.fromAccount() + " (transfer " + e.transferId() + ")");
        return new Result(false, List.of(debit, credit));
    }
}
