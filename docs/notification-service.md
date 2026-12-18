# notification-service (Step 2C)

Listens to `transfers.completed` (written by banking-service's outbox) and creates two notifications per transfer: a DEBIT alert for the sender and a CREDIT alert for the receiver. "Sending" is simulated by a log line (channel LOG). Port 8082, database `notification_db`.

## Flow for one message
1. `TransferCompletedListener` receives the record. Headers `eventId` and `correlationId` go into the logging context. Log: EVENT_RECEIVED.
2. `TransferEventHandler` parses and validates the JSON. A broken message throws `InvalidEventException`.
3. `NotificationProcessor.process` runs ONE database transaction: insert the eventId into `processed_events`, then insert the two notifications, each with status SENT or SUPPRESSED (see Rate limiting). If the eventId was already there, nothing else is written (duplicate).
4. The transaction commits. Only then does the listener call `ack.acknowledge()`, which commits the Kafka offset (OFFSET_COMMITTED).

Why this order: if the service dies between step 3 and 4, Kafka redelivers the message. Step 3 then sees the eventId and skips it. Result: at-least-once delivery from Kafka, exactly-once effect in the database. If the order were reversed (ack first) a crash would lose the notifications.

## Failures
- Handler throws (e.g. database down): retried 3 times, 1 second apart (EVENT_RETRY), then published to `transfers.completed.DLT` (EVENT_DEAD_LETTERED).
- Invalid JSON / missing fields: not retryable, straight to the DLT.
- After a dead-letter the offset is committed, so later messages are not blocked.
- The DLT record keeps the original key, payload and headers, plus headers describing the exception.

## API
`GET /api/v1/notifications?account=ACC-1001&limit=50` newest first. Optional `&status=SENT` or `&status=SUPPRESSED`. Swagger UI: http://localhost:8082/swagger-ui.html. Health: /actuator/health.

## Run
`mvn spring-boot:run -pl notification-service -Dspring-boot.run.profiles=local` (needs paywatch-kafka and paywatch-postgres).
Consumer group `notification-service` starts from `earliest` the first time, then continues from its committed offset.

## Hand test
1. Start banking-service (:8081) and notification-service (:8082).
2. Make a transfer in banking-service; within ~2 s the log shows EVENT_RECEIVED, NOTIFICATION_SAVED x2, OFFSET_COMMITTED. Check `GET /api/v1/notifications?account=<from account>`.
3. Catch-up: stop notification-service (Ctrl+C), make 3 transfers, start it again: it processes the 3 from the committed offset.
4. Rate limit (local profile: 3 per minute): make 5 transfers from the same account within one minute. The sender gets 3 NOTIFICATION_SAVED and 2 NOTIFICATION_SUPPRESSED; `?account=<from>&status=SUPPRESSED` lists 2. Wait for the next minute and transfer again: SENT.
5. Redis down: `docker stop paywatch-redis`, make a transfer: RATE_LIMIT_REDIS_UNAVAILABLE (WARN) and both alerts SENT. `docker start paywatch-redis` afterwards.
6. Bad message: in Kafka UI (http://localhost:8080) open topic `transfers.completed`, Produce Message, key `ACC-1`, value `{this is not json`, send. The log shows EVENT_DEAD_LETTERED and the message appears in topic `transfers.completed.DLT`. Following valid transfers still work.

## Rate limiting (Step 2D)
A customer should not get flooded with alerts. Each account may receive at most N alerts per minute
(`notification.rate-limit.max-per-minute`, default 5, 3 in the local profile).

- Redis keeps one counter per account per minute: key `rate:notif:{account}:{epoch minute}`. Each alert does INCR;
  the first one also sets EXPIRE 60 so old counters clean themselves up. A new minute means a new key, so the count starts at 0 again.
- Count within the limit: the alert is SENT. Above it: the row is still saved, with status SUPPRESSED, and NOTIFICATION_SUPPRESSED is logged.
- A suppressed alert is normal business, not a failure: no retry, no dead-letter, the event is in processed_events and the offset is acked.
- The duplicate check comes first, so a redelivered event never uses up quota.
- Fail open: if Redis is down or slow (500 ms timeout) the alert is allowed and RATE_LIMIT_REDIS_UNAVAILABLE is logged. Missing a limit is better than missing an alert or blocking the topic.
- Known limits: the window is fixed (a burst around the minute boundary can reach 2N); the Redis counter is not part of the DB transaction, so a rolled-back and retried event counts twice.
