# notification-service logging

Plain `event=NAME key=value` lines, same style as banking-service.
File: `<app.log-dir>/notification-service.log` (default `C:/paywatch/logs`, override with env `PAYWATCH_LOG_DIR`), rolling 10 MB / 14 days.
Pattern: `timestamp LEVEL [correlationId] [eventId] logger - message`.
Both ids come from the Kafka record headers (set by banking-service's outbox), so a transfer can be followed across both services with one `correlationId` search.

| event | level | when |
|---|---|---|
| EVENT_RECEIVED | INFO | message picked up: topic, partition, offset, eventId, key |
| NOTIFICATION_SAVED | INFO | one per notification (DEBIT and CREDIT) after the DB insert; this line is the simulated "send" |
| NOTIFICATION_SUPPRESSED | INFO | over the rate limit: row saved with status SUPPRESSED, not sent: notificationId, account, type, count, limit. Not an error |
| RATE_LIMIT_REDIS_UNAVAILABLE | WARN | Redis failed or timed out (500 ms); the alert is allowed (fail open): account, key, error |
| DUPLICATE_EVENT_SKIPPED | INFO | eventId already in processed_events; nothing written, offset still acked |
| OFFSET_COMMITTED | INFO | after the DB commit, offset acknowledged to Kafka |
| EVENT_RETRY | WARN | handler failed, will retry: retry=n/3, backoffMs, reason |
| EVENT_DEAD_LETTERED | ERROR | record published to transfers.completed.DLT, offset committed |
| HTTP_REQUEST | INFO | REST calls (actuator and swagger at DEBUG) |

Normal flow: EVENT_RECEIVED -> NOTIFICATION_SAVED x2 -> OFFSET_COMMITTED.
Duplicate: EVENT_RECEIVED -> DUPLICATE_EVENT_SKIPPED -> OFFSET_COMMITTED.
Over the limit: EVENT_RECEIVED -> NOTIFICATION_SAVED / NOTIFICATION_SUPPRESSED (one line per alert) -> OFFSET_COMMITTED.
Redis down: RATE_LIMIT_REDIS_UNAVAILABLE x2 -> NOTIFICATION_SAVED x2 -> OFFSET_COMMITTED.
Poison message: EVENT_RECEIVED -> EVENT_DEAD_LETTERED (no retries). Retriable failure: EVENT_RECEIVED -> EVENT_RETRY x3 -> EVENT_DEAD_LETTERED.
