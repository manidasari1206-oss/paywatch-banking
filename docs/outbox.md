# Transactional outbox (banking-service)

## The problem
When a transfer completes, other services (notifications, reconciliation) must hear about it through Kafka.
The naive way, "commit the transfer, then send to Kafka", breaks in two ways:
- the app crashes between the commit and the send: money moved, nobody is ever told;
- we send first and the database then rolls back: everyone is told about a transfer that never happened.

A database transaction cannot include Kafka, so we cannot make both happen atomically. That is the "dual write" problem.

## The idea
Don't send to Kafka inside the transfer at all. Write the event into a normal table, `outbox_events`, **in the same
database transaction** as the transfer. Either both commit or neither does. A separate background job then copies
rows from that table to Kafka.

```
POST /transfers
   └─ TransferProcessor  (ONE database transaction)
        ├─ lock accounts, check funds
        ├─ journal entry + balances
        ├─ transfers row (COMPLETED)
        └─ outbox_events row (TransferCompleted, published_at = NULL)   ← OutboxWriter
      COMMIT  (all of it, or nothing)

every 1 s: OutboxPublisher
   ├─ SELECT ... WHERE published_at IS NULL ORDER BY created_at LIMIT 50 FOR UPDATE SKIP LOCKED
   ├─ for each row: send to Kafka topic transfers.completed, key = from account,
   │                headers eventId / correlationId / eventType, and WAIT for the broker's ack
   ├─ ack received  → published_at = now()
   └─ send failed   → attempts + 1, last_error, stop this batch, back off (1 s, 2 s, 4 s ... max 30 s)
```

Rejected, failed and idempotent-replay requests never reach the end of that transaction, so they create no event.

## Why each detail is there
- **Key = from account, topic with 3 partitions.** Kafka keeps order only inside one partition, and the same key
  always goes to the same partition. So all events for one account are read in the order they happened.
- **created_at is set by the app after the account locks are taken.** For one account, that is the real order of
  the transfers. Postgres `now()` would be the start time of the transaction, which can be earlier than a
  transfer that got the lock first.
- **Stop the batch at the first failure.** If event 1 for an account fails and event 2 succeeded, consumers would
  see them out of order.
- **FOR UPDATE SKIP LOCKED.** Two publishers (two app instances) never send the same row at the same time. Each one
  skips rows the other has locked instead of waiting.
- **acks=all + enable.idempotence=true.** The broker confirms only after the record is safely stored, and the
  producer's own retries cannot create duplicates.
- **Wait for the ack before setting published_at.** Otherwise a row could be marked published although Kafka never got it.

## Delivery guarantee: at-least-once
Every event reaches Kafka at least once. It can arrive **twice** in two situations:
1. Kafka stored the record, but the app crashed before it could set `published_at`. The row is sent again.
2. Kafka was unreachable, the producer gave up (delivery timeout), and the record had in fact already reached the
   broker, which appends it when it comes back. Our retry is a second copy. Integration test (d) reproduces this by
   pausing the Kafka container.

So **consumers must de-duplicate by the `eventId` header**, for example a `processed_events(event_id)` table with a
unique key in the consumer's own transaction. Exactly-once delivery into Kafka would need Kafka transactions and
`read_committed` consumers. This project does not use them yet.

## Operating it
| What | Where |
|---|---|
| Switch the publisher on or off | `outbox.publisher.enabled` (rows still get written when it is off) |
| Poll interval / batch size | `outbox.publisher.poll-interval-ms` (1000), `outbox.publisher.batch-size` (50) |
| Back-log size | `GET /actuator/metrics/outbox.unpublished.count` |
| Stuck rows | `SELECT id, attempts, last_error FROM outbox_events WHERE published_at IS NULL ORDER BY created_at;` |
| See the messages | Kafka UI http://localhost:8080 → Topics → transfers.completed → Messages |
| Logs | `OUTBOX_EVENT_CREATED`, `OUTBOX_PUBLISHED`, `OUTBOX_PUBLISH_FAILED` (see banking-service/LOGGING.md) |
