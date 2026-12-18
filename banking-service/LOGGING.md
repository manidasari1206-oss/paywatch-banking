# banking-service logging guide

Logs go to three places:

| Where | What |
|---|---|
| Console | everything, same format as the file |
| `banking-service/logs/banking-service.log` | everything (rolls daily / 10 MB, 14 days kept, gzip) |
| `banking-service/logs/transactions.log` | **one JSON object per line**, only transfer and deposit lifecycle events |

`logs/` is git-ignored. Paths are relative to the folder the service runs in (`banking-service/` when you use `mvn spring-boot:run -pl banking-service`).

## Line format

```
2026-12-05 05:38:12.196 INFO  [demo-transfer-1] c.p.banking.service.TransferService - event=TRANSFER_REQUESTED from=ACC-1001 to=ACC-1002 amount=500.00
 timestamp               level [correlationId]   logger                                 message (event=... key=value ...)
```

`[-]` means the line was written outside a request (e.g. startup). Every message starts with `event=NAME` followed by `key=value` pairs, so `grep event=TRANSFER_` or `grep amount=500.00` just work.

## Following one transfer

Send your own id (or read it from the `X-Correlation-Id` response header; one is generated if you don't send it):

```
curl -X POST localhost:8081/api/v1/transfers -H "Content-Type: application/json" \
     -H "X-Correlation-Id: demo-transfer-1" -H "Idempotency-Key: demo-key-1" \
     -d '{"fromAccount":"ACC-1001","toAccount":"ACC-1002","amount":500.00}'

grep "\[demo-transfer-1\]" banking-service/logs/banking-service.log      # PowerShell: Select-String "\[demo-transfer-1\]"
grep demo-transfer-1 banking-service/logs/transactions.log
```
The same id is also stored in `transfers.correlation_id` and `journal_entries.correlation_id`, and appears in error responses as `correlationId`. Later phases will copy it into Kafka messages.

## Transfer lifecycle (all INFO, in this order)

| # | event | Logged by | Meaning |
|---|---|---|---|
| 1 | `TRANSFER_REQUESTED` from, to, amount, idempotencyKey | TransferService | request accepted by the API (JSON syntax and field format already OK) |
| 2 | `VALIDATION_PASSED` | TransferProcessor | amount valid, accounts differ, both accounts exist. No locks yet |
| 3 | `ACCOUNTS_LOCKED` lockOrder | TransferProcessor | `SELECT ... FOR UPDATE` done on both accounts, **lowest id first**; this is what prevents deadlocks. Time between 2 and 3 = waiting for other transfers |
| 4 | `BALANCE_CHECKED` available, required, result | TransferProcessor | accounts active and same currency; funds checked on the freshly locked rows. `result=OK`, or `result=INSUFFICIENT_FUNDS` (then a `TRANSFER_REJECTED` follows) |
| 5 | `JOURNAL_POSTED` journalEntryId, debitTotal, creditTotal | TransferProcessor | balanced ledger entry inserted (totals must be equal) |
| 6 | `BALANCES_UPDATED` before/after for both accounts | TransferProcessor | account balances changed (still inside the transaction) |
| 7 | `TRANSFER_COMPLETED` transferId, journalEntryId, durationMs | TransferService | logged **after commit**, so if you see it the money really moved |

Steps 2 to 6 happen in one database transaction. Step 7 and the failure lines below are logged by `TransferService`, outside it.

## When it does not complete

| Level | event | Meaning |
|---|---|---|
| WARN | `TRANSFER_REJECTED transferId reason=CODE: detail` | a business rule said no (`INVALID_AMOUNT`, `SAME_ACCOUNT`, `UNKNOWN_ACCOUNT`, `ACCOUNT_NOT_ACTIVE`, `CURRENCY_MISMATCH`, `INSUFFICIENT_FUNDS`). Nothing was changed. A `REJECTED` row was saved in `transfers`. You see the lifecycle lines up to the step that failed, then this line |
| ERROR | `TRANSFER_FAILED transferId ... transactionRolledBack=true` + stack trace | unexpected error. Everything was rolled back. A `FAILED` row was saved in `transfers` |

The `transfers` row is written in a separate transaction (`REQUIRES_NEW`), after the rollback, so it survives it.

## Other events

- `HTTP_REQUEST method path status durationMs`: one per request (actuator, swagger and api-docs are DEBUG only).
- Deposits: `DEPOSIT_REQUESTED`, `DEPOSIT_COMPLETED` (journalEntryId, balanceAfter, durationMs), `DEPOSIT_REJECTED` (WARN), `DEPOSIT_FAILED` (ERROR).
- `CUSTOMER_CREATED`, `ACCOUNT_OPENED`: ids only.
- `UNHANDLED_ERROR` (ERROR + stack trace): something failed outside a transfer/deposit.

## transactions.log (JSON)

```
{"ts":"2026-12-05T05:38:12.236Z","event":"TRANSFER_COMPLETED","correlationId":"demo-transfer-1","from":"ACC-1001","to":"ACC-1002","amount":"500.00","status":"COMPLETED","durationMs":40}
{"ts":"...","event":"TRANSFER_REJECTED","correlationId":"demo-reject-1","from":"ACC-1001","to":"ACC-1002","amount":"9999.00","status":"REJECTED","reason":"INSUFFICIENT_FUNDS: available 500.00, requested 9999.00","durationMs":14}
```
Fields: `ts`, `event`, `correlationId`, `idempotencyKey` (transfers sent through the API), `from`, `to` (deposits only have `to`), `amount`, `status` (REQUESTED / COMPLETED / REJECTED / FAILED), `reason` (only if rejected or failed), `durationMs` (not on REQUESTED). Each request writes a `REQUESTED` line and one final line. Handy with `jq`, for example `jq 'select(.status=="REJECTED")' logs/transactions.log`.

## DEBUG (off by default)

```
mvn spring-boot:run -pl banking-service -Dspring-boot.run.profiles=local,debug-sql
```
turns on Hibernate SQL statements and transaction begin / commit / rollback (`JpaTransactionManager`). Parameter values are not logged.

## What is never logged

Names and email addresses (customers appear only as `customerId`), request bodies, transfer notes, database passwords. Account numbers and amounts are logged. Client-supplied correlation ids and account numbers are format-checked (letters, digits, `.`, `_`, `-`) so nobody can forge log lines.

## Idempotency (POST /transfers)

Every transfer request carries an `Idempotency-Key` header. Redis key `idem:transfer:{key}` holds `PROCESSING:{hash}` for 30 s while the transfer runs, then the stored response for 24 h. `hash` is the SHA-256 of `from|to|amount`. All lines carry the correlationId, and `idempotencyKey=` is in the message.

| Level | event | Meaning |
|---|---|---|
| INFO | `IDEMPOTENCY_KEY_STORED` transferId, status, httpStatus, ttlSeconds | the final response (COMPLETED or REJECTED) was saved in Redis for 24 h |
| INFO | `IDEMPOTENT_REPLAY` transferId, status, httpStatus, `source=redis` or `source=db` | a retry got the stored response back (header `Idempotent-Replay: true`). The ledger was not touched |
| WARN | `IDEMPOTENCY_KEY_REUSED` | same key, different from/to/amount: 422, nothing done |
| WARN | `IDEMPOTENCY_IN_PROGRESS` | same key while the first request is still running: 409 with `Retry-After: 1` |
| WARN | `IDEMPOTENCY_DB_BACKSTOP` transferId, status, trigger | Redis did not know the key but the database did. `trigger=existing_row`: found before processing (Redis flushed, expired or down). `trigger=unique_constraint`: two requests raced past Redis and the unique index on `transfers.idempotency_key` stopped the second one (its transaction rolled back) |
| INFO | `IDEMPOTENCY_KEY_RELEASED reason=transfer_failed` | the transfer FAILED (500), so the key was deleted and the client can retry with it |
| WARN | `IDEMPOTENCY_STORE_UNAVAILABLE` operation, error, `fallback=db_unique_index` | Redis is down or timed out (500 ms). The request carries on, protected by the database alone |
| WARN | `TRANSFER_DUPLICATE_KEY ... transactionRolledBack=true` | logged by TransferService just before `IDEMPOTENCY_DB_BACKSTOP trigger=unique_constraint` |

Following one key across retries:
```
grep "idempotencyKey=demo-key-1" banking-service/logs/banking-service.log
grep '"idempotencyKey":"demo-key-1"' banking-service/logs/transactions.log
redis-cli -p 6379 GET idem:transfer:demo-key-1            # or: docker exec paywatch-redis redis-cli GET idem:transfer:demo-key-1
```
In the database, `transfers.idempotency_key` and `transfers.request_hash` are set on every row the API writes (COMPLETED, REJECTED and FAILED).

## Outbox and Kafka (see docs/outbox.md)

| Level | event | Logged by | Meaning |
|---|---|---|---|
| INFO | `OUTBOX_EVENT_CREATED` eventId, eventType, transferId, partitionKey | OutboxWriter | an event row was written inside the transfer's transaction. It is logged before COMMIT; if you later see `TRANSFER_FAILED` for the same correlationId, the row was rolled back with everything else |
| INFO | `OUTBOX_PUBLISHED` eventId, eventType, topic, partition, offset, key, attempts | OutboxPublisher | Kafka acknowledged the record (acks=all) and `published_at` was set. `attempts` = earlier failed tries |
| WARN | `OUTBOX_PUBLISH_FAILED` eventId, key, attempts, error | OutboxPublisher | sending failed (Kafka down, timeout...). The row stays unpublished with `attempts+1` and `last_error`. The rest of the batch waits |
| WARN | `OUTBOX_PUBLISHER_BACKOFF` reason, consecutiveFailures, backoffMs | OutboxPublisher | the publisher pauses before the next try (1 s, doubling, max 30 s) |
| WARN | `OUTBOX_PUBLISHER_ERROR` error | OutboxPublisher | something else went wrong (database down, topic setup failed). The job keeps running |

The publisher runs on a background thread, so it has no HTTP request. While it handles a row it puts that row's `correlation_id` into the MDC, so `OUTBOX_PUBLISHED` and `OUTBOX_PUBLISH_FAILED` lines show the **original request's** correlationId. `grep "\[<id>\]"` therefore shows a transfer from the HTTP call all the way to its Kafka offset. The same id is in the Kafka record header `correlationId`, next to `eventId` and `eventType`.

Kafka's own client logs are set to WARN (and its reconnect messages to ERROR) in logback-spring.xml, otherwise they flood the log while the broker is down.
