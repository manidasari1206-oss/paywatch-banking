package com.paywatch.notification.service;

import com.paywatch.notification.domain.Notification;
import com.paywatch.notification.domain.NotificationStatus;
import com.paywatch.notification.domain.NotificationType;
import com.paywatch.notification.domain.TransferCompletedEvent;
import com.paywatch.notification.ratelimit.NotificationRateLimiter;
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

    /** One saved notification plus the rate-limit decision that set its status. */
    public record Saved(Notification notification, NotificationRateLimiter.Decision decision) {
    }

    /** duplicate = true: the eventId was already processed, nothing was written. */
    public record Result(boolean duplicate, List<Saved> saved) {
    }

    private final ProcessedEventRepository processedEvents;
    private final NotificationRepository notifications;
    private final NotificationRateLimiter rateLimiter;

    public NotificationProcessor(ProcessedEventRepository processedEvents, NotificationRepository notifications,
                                 NotificationRateLimiter rateLimiter) {
        this.processedEvents = processedEvents;
        this.notifications = notifications;
        this.rateLimiter = rateLimiter;
    }

    @Transactional
    public Result process(TransferCompletedEvent e) {
        // Duplicate check FIRST: a redelivered event must not use up any rate-limit quota
        if (!processedEvents.insertIfAbsent(e.eventId())) {
            return new Result(true, List.of());
        }
        Saved debit = save(e, e.fromAccount(), NotificationType.DEBIT,
                "Debit alert: " + e.amount().toPlainString() + " " + e.currency() + " sent from " + e.fromAccount()
                        + " to " + e.toAccount() + " (transfer " + e.transferId() + ")");
        Saved credit = save(e, e.toAccount(), NotificationType.CREDIT,
                "Credit alert: " + e.amount().toPlainString() + " " + e.currency() + " received in " + e.toAccount()
                        + " from " + e.fromAccount() + " (transfer " + e.transferId() + ")");
        return new Result(false, List.of(debit, credit));
    }

    /**
     * Over the limit is not an error: the row is still saved, as SUPPRESSED.
     * Note: the Redis INCR is not part of the DB transaction. If the transaction later rolls back and the
     * event is retried, that alert is counted twice. Acceptable for alert throttling.
     */
    private Saved save(TransferCompletedEvent e, String account, NotificationType type, String message) {
        NotificationRateLimiter.Decision decision = rateLimiter.tryAcquire(account);
        NotificationStatus status = decision.allowed() ? NotificationStatus.SENT : NotificationStatus.SUPPRESSED;
        return new Saved(notifications.insert(e.eventId(), account, type, message, status), decision);
    }
}
