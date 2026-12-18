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
     -H "X-Correlation-Id: demo-transfer-1" \
     -d '{"fromAccount":"ACC-1001","toAccount":"ACC-1002","amount":500.00}'

grep "\[demo-transfer-1\]" banking-service/logs/banking-service.log      # PowerShell: Select-String "\[demo-transfer-1\]"
grep demo-transfer-1 banking-service/logs/transactions.log
```
The same id is also stored in `transfers.correlation_id` and `journal_entries.correlation_id`, and appears in error responses as `correlationId`. Later phases will copy it into Kafka messages.

## Transfer lifecycle (all INFO, in this order)

| # | event | Logged by | Meaning |
|---|---|---|---|
| 1 | `TRANSFER_REQUESTED` from, to, amount | TransferService | request accepted by the API (JSON syntax and field format already OK) |
| 2 | `VALIDATION_PASSED` | TransferProcessor | amount valid, accounts differ, both accounts exist. No locks yet |
| 3 | `ACCOUNTS_LOCKED` lockOrder | TransferProcessor | `SELECT ... FOR UPDATE` done on both accounts, **lowest id first**; this is what prevents deadlocks. Time between 2 and 3 = waiting for other transfers |
| 4 | `BALANCE_CHECKED` available, required | TransferProcessor | accounts active, same currency, enough money (checked on the freshly locked rows) |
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
Fields: `ts`, `event`, `correlationId`, `from`, `to` (deposits only have `to`), `amount`, `status` (REQUESTED / COMPLETED / REJECTED / FAILED), `reason` (only if rejected or failed), `durationMs` (not on REQUESTED). Each request writes a `REQUESTED` line and one final line. Handy with `jq`, for example `jq 'select(.status=="REJECTED")' logs/transactions.log`.

## DEBUG (off by default)

```
mvn spring-boot:run -pl banking-service -Dspring-boot.run.profiles=local,debug-sql
```
turns on Hibernate SQL statements and transaction begin / commit / rollback (`JpaTransactionManager`). Parameter values are not logged.

## What is never logged

Names and email addresses (customers appear only as `customerId`), request bodies, transfer notes, database passwords. Account numbers and amounts are logged. Client-supplied correlation ids and account numbers are format-checked (letters, digits, `.`, `_`, `-`) so nobody can forge log lines.
