# reconciliation-service logging

Plain `event=NAME key=value` lines, same style as the other services.
File: `<app.log-dir>/reconciliation-service.log` (default `C:/paywatch/logs`, override with env `PAYWATCH_LOG_DIR`), rolling 10 MB / 14 days.
Pattern: `timestamp LEVEL [correlationId] [eventId] [run=runId] logger - message`.
- Consumer lines carry the transfer's correlationId and eventId from the Kafka headers.
- Run lines carry `run=<id>`. A scheduled run uses correlationId `recon-run-<id>`, a manual run the HTTP request's id. That id is sent to banking-service as `X-Correlation-Id`, so banking-service's log shows the reconciliation calls under the same id.

## Consumer
| event | level | when |
|---|---|---|
| RECON_EVENT_STORED | INFO | new event saved in received_events: eventId, transferId, amount, partition, offset |
| DUPLICATE_EVENT_SKIPPED | INFO | eventId already stored; nothing written, offset still acked |
| OFFSET_COMMITTED | INFO | after the DB commit, offset acknowledged |
| EVENT_RETRY | WARN | handling failed, retry n/3 |
| EVENT_DEAD_LETTERED | ERROR | sent to transfers.completed.DLT, offset committed |

## Runs
| event | level | when |
|---|---|---|
| RECON_RUN_STARTED | INFO | runId, trigger (SCHEDULED/MANUAL), cutoff, graceSeconds, minTransferId |
| RECON_MATCHED | INFO | matched, transfersChecked, eventsChecked |
| RECON_DISCREPANCY_FOUND | WARN | a NEW discrepancy: type, transferId or account, expected, actual (still-open ones are only counted) |
| RECON_DISCREPANCY_RESOLVED | INFO | an OPEN discrepancy was not found again |
| RECON_RUN_COMPLETED | INFO | counts (discrepancies, new, stillOpen, resolved) and durationMs |
| RECON_RUN_FAILED | ERROR | banking-service unreachable or another error; nothing opened or resolved. Also at startup for a run interrupted by a stop |
| RECON_RUN_SKIPPED | INFO | scheduled run skipped because another run is in progress |
| HTTP_REQUEST | INFO | REST calls (actuator and swagger at DEBUG) |

Useful searches: `grep "type=MISSING_EVENT" logs/reconciliation-service.log`, `grep "run=7" ...` for one run.
