# reconciliation-service (Step 3)

The watchdog. It checks that what banking-service says happened and what was announced on Kafka agree, and that
the ledger itself adds up. Port 8083, database `recon_db`.

## Two halves
**1. Collect events.** A Kafka consumer (group `reconciliation-service`, its own offsets, independent of
notification-service) stores every TransferCompleted event in `received_events`. eventId is the primary key, so a
redelivered event is stored once (DUPLICATE_EVENT_SKIPPED). The offset is acked after the insert commits. Failures
are retried 3 times, 1 s apart, then sent to `transfers.completed.DLT`. Bad JSON goes straight to the DLT.

**2. Compare (a "run").** Every 60 s (`recon.schedule.*`), or on `POST /api/v1/reconciliation/run`:
1. Insert a run row with status RUNNING. The database allows only one RUNNING run, so a second request gets 409.
2. Ask banking-service (REST, 2 s connect / 5 s read timeout) for:
   - all COMPLETED transfers older than the grace window (`recon.grace-seconds`), page by page. Transfers below `recon.min-transfer-id` are ignored, because transfers made before Step 2B never had an event.
   - the ledger summary: total debits, total credits, and per account the `balance` column and the balance recomputed from its journal lines.
3. Load our received events and compare:

| check | meaning |
|---|---|
| MISSING_EVENT | a COMPLETED transfer, but no event arrived |
| PHANTOM_EVENT | an event whose transfer is not COMPLETED in banking. Checked with `GET /api/v1/transfers/{id}`, because recent transfers are not in the list |
| MISMATCH | the event and the transfer disagree on amount, accounts or journalEntryId |
| UNBALANCED_LEDGER | total debits != total credits |
| BALANCE_DRIFT | an account's balance column != the sum of its journal lines |

4. Store the result in ONE transaction:
   - a new problem becomes an OPEN discrepancy;
   - a problem that is still there only refreshes `last_seen_at`. A unique index on the key of open discrepancies prevents a second copy;
   - an OPEN discrepancy that was not found this time becomes RESOLVED;
   - the run becomes COMPLETED.

**Why the grace window:** a transfer commits first, its event arrives a moment later (outbox poll + Kafka + consumer).
Without the wait, every fresh transfer would look like a MISSING_EVENT.

**Why a failed run changes nothing:** if banking-service is down, we do not know the truth. Opening or resolving
discrepancies from half the data would create false alarms or hide real ones. So the run is marked FAILED with the
error, and the next run tries again.

## API
- `POST /api/v1/reconciliation/run`: runs now and returns the finished run. A banking outage gives status FAILED. 409 if a run is in progress.
- `GET /api/v1/reconciliation/runs?limit=20`: newest first.
- `GET /api/v1/reconciliation/discrepancies?status=OPEN|RESOLVED`: newest first.
- Swagger: http://localhost:8083/swagger-ui.html. Health: /actuator/health.

banking-service has two INTERNAL read-only endpoints for this (not for customers):
`GET /api/v1/reconciliation/transfers?from=&to=&page=&size=` and `GET /api/v1/reconciliation/ledger-summary`.

## Run
`mvn spring-boot:run -pl reconciliation-service -Dspring-boot.run.profiles=local`. Needs paywatch-kafka and
paywatch-postgres (recon_db), and banking-service on :8081 for the runs. The local profile sets grace 20 s and min transfer id 10.

## Known limits (learning project)
- Every run compares everything from `min-transfer-id` on; fine for thousands of transfers, not for millions. A real system would reconcile per time window or per day.
- The DLT topic is shared with notification-service. The DLT record's `kafka_dlt-original-consumer-group` header tells which group gave up on it.
