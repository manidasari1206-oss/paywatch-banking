# notification-service (Step 2C)

Listens to `transfers.completed` (written by banking-service's outbox) and creates two notifications per transfer: a DEBIT alert for the sender and a CREDIT alert for the receiver. "Sending" is simulated by a log line (channel LOG). Port 8082, database `notification_db`.

## Flow for one message
1. `TransferCompletedListener` receives the record. Headers `eventId` and `correlationId` go into the logging context. Log: EVENT_RECEIVED.
2. `TransferEventHandler` parses and validates the JSON. A broken message throws `InvalidEventException`.
3. `NotificationProcessor.process` runs ONE database transaction: insert the eventId into `processed_events`, then insert the two notifications. If the eventId was already there, nothing else is written (duplicate).
4. The transaction commits. Only then does the listener call `ack.acknowledge()`, which commits the Kafka offset (OFFSET_COMMITTED).

Why this order: if the service dies between step 3 and 4, Kafka redelivers the message. Step 3 then sees the eventId and skips it. Result: at-least-once delivery from Kafka, exactly-once effect in the database. If the order were reversed (ack first) a crash would lose the notifications.

## Failures
- Handler throws (e.g. database down): retried 3 times, 1 second apart (EVENT_RETRY), then published to `transfers.completed.DLT` (EVENT_DEAD_LETTERED).
- Invalid JSON / missing fields: not retryable, straight to the DLT.
- After a dead-letter the offset is committed, so later messages are not blocked.
- The DLT record keeps the original key, payload and headers, plus headers describing the exception.

## API
`GET /api/v1/notifications?account=ACC-1001&limit=50` newest first. Swagger UI: http://localhost:8082/swagger-ui.html. Health: /actuator/health.

## Run
`mvn spring-boot:run -pl notification-service -Dspring-boot.run.profiles=local` (needs paywatch-kafka and paywatch-postgres).
Consumer group `notification-service` starts from `earliest` the first time, then continues from its committed offset.

## Hand test
1. Start banking-service (:8081) and notification-service (:8082).
2. Make a transfer in banking-service; within ~2 s the log shows EVENT_RECEIVED, NOTIFICATION_SAVED x2, OFFSET_COMMITTED. Check `GET /api/v1/notifications?account=<from account>`.
3. Catch-up: stop notification-service (Ctrl+C), make 3 transfers, start it again: it processes the 3 from the committed offset.
4. Bad message: in Kafka UI (http://localhost:8080) open topic `transfers.completed`, Produce Message, key `ACC-1`, value `{this is not json`, send. The log shows EVENT_DEAD_LETTERED and the message appears in topic `transfers.completed.DLT`. Following valid transfers still work.
