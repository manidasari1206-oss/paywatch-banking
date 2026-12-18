# Observability: metrics with Prometheus and Grafana (Step 4A)

All three services expose Prometheus metrics. Prometheus scrapes them every 5 seconds, Grafana draws them. Everything runs locally in Docker and is free. No business behaviour changed: the metrics only count what already happens.

## How it fits together

```
banking-service :8081  --\
notification-service :8082 --+--  /actuator/prometheus  <--(every 5 s)--  Prometheus :9090  <--  Grafana :3000
reconciliation-service :8083 --/                                           (alert rules)         (PayWatch Overview)
```

- The services run on the Windows host, not in Docker. The Prometheus container reaches them as `host.docker.internal:8081/8082/8083`.
- Every metric carries the tag `application=<service name>` (set once in `application.yml`: `management.metrics.tags.application`).
- Files: `infra/prometheus/prometheus.yml`, `infra/prometheus/alerts.yml`, `infra/grafana/provisioning/` (datasource + dashboard loader), `infra/grafana/dashboards/paywatch-overview.json`.
- Data lives in the named volumes `paywatch-prometheus-data` and `paywatch-grafana-data`, so a container restart loses nothing.

## Start it and open it

```
cd C:\paywatch\infra
docker compose up -d prometheus grafana
```

| What | URL | Notes |
|---|---|---|
| Prometheus | http://localhost:9090 | Status > Targets must show 3 targets UP. Alerts page: http://localhost:9090/alerts |
| Grafana | http://localhost:3000 | login `admin` / `admin` (local only). Dashboards > "PayWatch Overview" (opens by itself, no clicking to set up) |
| Raw metrics of one service | http://localhost:8081/actuator/prometheus (also 8082, 8083) | the text Prometheus reads |

The services must be restarted once after this step (new dependency and config). A target shows DOWN while its service is stopped; that is expected.

## The metrics

Prometheus names: dots become underscores, counters get `_total`.

### banking-service

| Metric | Type | Tags | Meaning |
|---|---|---|---|
| `transfers_total` | counter | `result` = completed / rejected / failed | Transfer attempts by outcome. completed = money moved. rejected = business rule said no (insufficient funds, closed account...). failed = unexpected error, rolled back. A replayed request (same Idempotency-Key) is NOT counted here |
| `idempotent_replays_total` | counter | none | POST /transfers answered from a stored result (Redis or the DB backstop) instead of running again |
| `outbox_unpublished_count` | gauge | none | Outbox rows not yet acknowledged by Kafka. Normally 0. Grows when Kafka is down. NaN if the database cannot be read |

### notification-service

| Metric | Type | Tags | Meaning |
|---|---|---|---|
| `notifications_total` | counter | `status` = SENT / SUPPRESSED | Notifications saved after the DB commit. SUPPRESSED = over the Redis rate limit |
| `dead_lettered_events_total` | counter | none | Records published to `transfers.completed.DLT` (after 3 retries, or immediately for invalid messages) |
| `ratelimit_redis_unavailable_total` | counter | none | Rate-limit checks that failed open because Redis could not be asked |
| `notification_events_processed_total`, `notification_events_duplicate_total` | counter | none | Existing: events handled / redelivered duplicates skipped |

### reconciliation-service

| Metric | Type | Tags | Meaning |
|---|---|---|---|
| `recon_runs_total` | counter | `status` = COMPLETED / FAILED / SKIPPED | Runs by outcome. FAILED = banking-service unreachable or a DB error (nothing was opened or resolved). SKIPPED = a run was already in progress |
| `recon_discrepancies_open` | gauge | `type` = MISSING_EVENT / PHANTOM_EVENT / MISMATCH / UNBALANCED_LEDGER / BALANCE_DRIFT | OPEN rows in the discrepancies table, read from the database on every scrape |
| `dead_lettered_events_total` | counter | none | Same meaning as in notification-service |
| `recon_events_duplicate_total` | counter | none | Existing: redelivered events skipped (already stored) |

Tags are always from a fixed small set. Account numbers, transfer ids and event ids are never used as tags (each distinct value would create a new time series).

### Built in (Spring Boot / Micrometer, nothing written by us)

| Metric | Used for |
|---|---|
| `kafka_consumer_fetch_manager_records_lag_max` | Consumer lag. Tags `application` and `client_id` (`consumer-<group-id>-N`; group id = service name). Largest lag over the consumer's partitions. Comes from Spring Kafka's Micrometer consumer metrics, no extra code. Per-partition `records_lag` (with `topic`/`partition` tags) also appears once partitions are being fetched |
| `jvm_memory_used_bytes{area="heap"}` | JVM heap |
| `hikaricp_connections_active / _idle / _max` | Database connection pool |
| `up` | Written by Prometheus itself: 1 = last scrape worked, 0 = service not answering |

## Dashboard "PayWatch Overview": exact PromQL per panel

| Panel | PromQL |
|---|---|
| Transfers per minute by result | `sum by (result) (rate(transfers_total[1m])) * 60` |
| Outbox unpublished | `outbox_unpublished_count` |
| Notifications per minute: SENT vs SUPPRESSED | `sum by (status) (rate(notifications_total[1m])) * 60` |
| Consumer lag per group | `max by (application, client_id) (kafka_consumer_fetch_manager_records_lag_max)` |
| Dead-lettered records per service (last 5 min) | `sum by (application) (increase(dead_lettered_events_total[5m]))` |
| Reconciliation runs per minute by status | `sum by (status) (rate(recon_runs_total[5m])) * 60` |
| Open discrepancies by type | `sum by (type) (recon_discrepancies_open)` |
| Idempotent replays per minute | `sum(rate(idempotent_replays_total[1m])) * 60` |
| JVM heap used per service | `sum by (application) (jvm_memory_used_bytes{area="heap"})` |
| HikariCP connections per service | `hikaricp_connections_active`, `hikaricp_connections_idle`, `hikaricp_connections_max` (legend `{{application}} ...`) |

`rate(x[1m])` is "per second averaged over the last minute", so `* 60` gives "per minute". A flat line at 0 means nothing happened (the counters are created at startup, so they exist from the first scrape).

## Alert rules (`infra/prometheus/alerts.yml`)

Rules only: they show as firing on http://localhost:9090/alerts. There is no Alertmanager yet, so nothing is sent anywhere.

| Alert | Expression | For |
|---|---|---|
| OutboxBacklog | `outbox_unpublished_count > 0` | 2m |
| EventDeadLettered | `increase(dead_lettered_events_total[5m]) > 0` | none (fires at once, clears after the 5 minute window) |
| ReconRunFailed | `increase(recon_runs_total{status="FAILED"}[5m]) > 0` | none |
| OpenDiscrepancies | `sum by (application) (recon_discrepancies_open) > 0` | 5m |
| ServiceDown | `up == 0` | 30s |

Check the file without starting anything: `docker run --rm --entrypoint promtool -v "%cd%\infra\prometheus:/p:ro" prom/prometheus:v2.55.1 check rules /p/alerts.yml`.

## Limits worth knowing

- Counters start at 0 when a service restarts. `rate()` and `increase()` handle that; the raw `_total` numbers do not survive a restart.
- A stopped service has no data, not zeros: its graphs stop, and `ServiceDown` fires.
- `records_lag_max` only has a value after the consumer has fetched at least once.
- Grafana and Prometheus passwords/ports are for a local learning setup only.
