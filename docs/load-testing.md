# Load and failure testing (Step 5)

Two helpers, no changes to the services:

| File | What it does |
|---|---|
| `scripts/load-test.ps1` | sends many transfers in parallel and prints status counts, throughput and latency |
| `scripts/verify-after-load.sql` | queries for DBeaver that prove nothing was lost or duplicated |

Everything below marked **observed** I ran on a throwaway copy of the stack (own Kafka, Postgres, Redis, services on other ports) on this machine. Anything marked **from the code** or **not sure** I did not see happen. The numbers are for orientation, not a benchmark.

## 1. Before you start

- Docker containers up: `paywatch-postgres`, `paywatch-redis`, `paywatch-kafka`, `paywatch-prometheus`, `paywatch-grafana` (plus `paywatch-loki`, `paywatch-alloy`, `paywatch-jaeger` if you want logs and traces).
- The three services running (profile `local`). Start banking with `-Dspring-boot.run.workingDirectory=C:/paywatch`, otherwise Alloy does not see its logs.
- The two test accounts exist and have money. The defaults are `ACC-1003` and `ACC-1004`. `-Mode hotspot` needs `Total x Amount` in PairA. To add money:
  ```powershell
  # deposits are admin only: sign in first (password from infra/.env, read from the environment variable PAYWATCH_ADMIN_PASSWORD)
  $login = @{ username = 'admin'; password = $env:PAYWATCH_ADMIN_PASSWORD } | ConvertTo-Json
  $token = (Invoke-RestMethod -Method Post http://localhost:8081/api/v1/auth/login -ContentType application/json -Body $login).token
  Invoke-RestMethod -Method Post http://localhost:8081/api/v1/accounts/ACC-1003/deposits -ContentType application/json -Headers @{ Authorization = "Bearer $token" } -Body '{"amount":1000}'
  ```
- Grafana: http://localhost:3000, time range "Last 15 minutes", refresh 5s.

## 2. Run it

```powershell
$env:PAYWATCH_ADMIN_PASSWORD = '<admin password from infra/.env>'   # the script signs in as admin
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\load-test.ps1 -Mode mixed -Total 200 -Concurrency 10
```

| Parameter | Default | Meaning |
|---|---|---|
| `-Total` | 200 | number of transfers |
| `-Concurrency` | 10 | requests in flight at the same time (one runspace each) |
| `-PairA`, `-PairB` | ACC-1003, ACC-1004 | the two accounts |
| `-Amount` | 1 | amount of each transfer |
| `-Mode` | mixed | `mixed`: half A->B, half B->A at the same time. `hotspot`: all A->B |
| `-BaseUrl` | http://localhost:8081 | banking-service |
| `-TimeoutSec` | 60 | a request with no answer after this long counts as an error |

Every request has a new `Idempotency-Key` and the correlation id `load-<n>`. A second run re-uses `load-1`, `load-2`... so use the time range when you search.

Why two modes: in `mixed`, A->B and B->A transfers need the same two account rows in opposite directions. The code always locks the lower account id first, so this must finish with **no deadlock**. `hotspot` is the plain worst case for lock waiting.

## 3. Read the result

```
=== Results ===
  201 Created              : 200
  4xx                      : 0
  5xx                      : 0
  No answer / errors       : 0
Throughput : 16.5 requests/s ...
Latency ms : p50=471  p95=1,365  p99=1,683  max=2,785
Duration   : 12.11 s
Balances after : ... sum=...   Sum of the two accounts is unchanged (expected).
```

- **201**: completed. For a clean run this is `Total`.
- **4xx**: business answers, not faults. `422` with "available X, requested Y" means the source account ran out of money. `409` means the same key was still being processed (it should not happen here, every key is new).
- **5xx**: a transfer failed and was rolled back (`500`). Expected 0 unless you are running a failure experiment.
- **No answer / errors**: timeout or refused connection. The script keeps going and counts them.
- **Latency** only covers requests that got an answer. p95 is the value 95% of requests were faster than.
- **Why throughput is modest and latency grows with concurrency (observed):** all transfers use the same two account rows, which are locked one transfer at a time. More concurrency does not add throughput, it only makes requests wait longer. Mine gave 11 to 25 transfers/s, p50 200 to 640 ms. The first run after a restart is slower (cold JVM).
- The script prints both balances and their sum before and after. The sum must be the same in both modes.

Then run `scripts/verify-after-load.sql` (instructions at the top of that file). Run section 0 **before** the load, sections A to D after.

Deadlock check, in Grafana Explore with Loki: `{service="banking-service"} |~ "(?i)deadlock"` should return nothing.

## 4. What to watch during the run

**Grafana "PayWatch Overview"** (http://localhost:3000/d/paywatch-overview or Dashboards)
- *Transfers per minute by result*: the completed line jumps to your throughput x 60. A `failed` or `rejected` line should stay flat.
- *Outbox unpublished*: blips up and falls back to 0 within a second or two.
- *Notifications per minute: SENT vs SUPPRESSED*: with the local rate limit (3 per account per minute) nearly everything is SUPPRESSED during a load. That is correct.
- *Consumer lag per group*: small, goes back to 0.
- *Dead-lettered records*: stays 0.
- *Open discrepancies by type* and *Reconciliation runs per minute*.
- *HikariCP connections per service*: banking's active connections rise towards the maximum.
- *Idempotent replays per minute*: 0 in a normal run.

**Loki** (Explore, datasource Loki, or the "PayWatch Logs" dashboard)
- One request: `{service=~".+"} |= "load-17"` (also type `load-17` in the dashboard's correlationId box).
- Problems only: `{level=~"WARN|ERROR"}`
- Events per second: `sum by (event) (count_over_time({service=~".+-service"} |= "event=" | regexp "event=(?P<event>[A-Z_]+)" [1m]))`
- Redis trouble: `{service=~".+-service"} |~ "event=(IDEMPOTENCY_STORE_UNAVAILABLE|RATE_LIMIT_REDIS_UNAVAILABLE)"`
- Kafka trouble: `{service="banking-service"} |~ "event=OUTBOX_PUBLISH"`

**Jaeger** (http://localhost:16686)
- Service `banking-service`, tag `correlationId=load-17`: the whole story of one transfer.
- Slow ones: Service `banking-service`, Operation `http post /api/v1/transfers`, Min Duration `1s`. The time is spent waiting for the account locks inside the request.
- Failures: add the tag `error=true`.
- With 100% sampling, 200 transfers is about 1000 spans: fine. Jaeger keeps at most 20,000 traces in memory.

**Prometheus alerts** (http://localhost:9090/alerts): `OutboxBacklog` (after 2 minutes), `EventDeadLettered`, `OpenDiscrepancies` (after 5 minutes), `ServiceDown`.

## 5. Failure experiments

Run each one **while a load is running**, so use a bigger `-Total`, for example `-Total 1500` (about 1.5 to 2 minutes). Do one at a time, and let everything settle (outbox 0, no open discrepancies) before the next.

### Experiment 1: Kafka stops and starts

```powershell
docker stop paywatch-kafka      # about 15 s into the load; it takes a few seconds to stop
# wait 30 to 60 s
docker start paywatch-kafka
```

**Observed**
- The load is **not affected**: all transfers still return 201, 0 errors. The transfer never talks to Kafka, it only writes the outbox row.
- *Outbox unpublished* climbs by one per transfer (459 in my run) and stays there.
- Banking logs `OUTBOX_PUBLISH_FAILED` (the send gives up after about 10 s), then `OUTBOX_PUBLISHER_BACKOFF` with a growing pause (1, 2, 4 ... up to 30 s).
- After `docker start`: the backlog drained completely about 25 s later, because the publisher may be in a back-off pause of up to 30 s first. Then it sends 50 rows per round.
- Reconciliation shows `MISSING_EVENT` for transfers older than 20 s whose event has not arrived. They turn RESOLVED on the next run after the events arrive (runs are 60 s apart).

**From the code**
- Delivery is at-least-once: a send that timed out can still reach Kafka, then the retry sends it again. Notification and reconciliation ignore the second copy (primary key on `eventId`), so the counts in section D and E of the SQL still match.
- The `OutboxBacklog` alert fires if the backlog lasts more than 2 minutes.
- Kafka's data survives `docker stop` / `docker start`. It would not survive `docker rm` or `docker compose down` (no volume).

### Experiment 2: notification-service stops and starts

Stop it with Ctrl+C in its terminal, wait 30 to 60 s, start it again.

**Observed**
- The load is **not affected**. Events pile up in Kafka for the notification group only: in my run the lag was 300 after 300 transfers (150 on each of the two busy partitions). The reconciliation group stayed at 0, it is a separate consumer group.
- After the restart the backlog was gone within about 10 s of the service being ready. Nothing was lost or duplicated (processed events = outbox rows).
- During the catch-up nearly all notifications are SUPPRESSED, because they are all handled inside the same minute (3 per account per minute).

**Where to look, and a catch**
- **The "Consumer lag per group" panel cannot show this lag.** The lag number is produced by the notification-service's own Kafka consumer. When the service is stopped there is nothing to scrape, so the line stops (Prometheus shows `up = 0`, and `ServiceDown` fires after 30 s). After the restart it reappears with the backlog as its first value and falls to 0. This is how the metric works, I did not look at the panel itself.
- To see the lag **while the service is down**, use Kafka UI: http://localhost:8080, Consumers, `notification-service`.

### Experiment 3: Redis stops and starts

```powershell
docker stop paywatch-redis
# wait 30 s
docker start paywatch-redis
```

**Observed (load of 1200 transfers, Redis down for about 40 s)**
- Every transfer still returned 201: 1200 of 1200, no 4xx, no 5xx.
- It gets **slower**. The Redis timeout is 500 ms and a transfer makes two Redis calls, so up to about 1 s extra. My average rose from about 0.8 s to 1.1 to 2.0 s at concurrency 10. I did not check whether a refused connection fails faster than the timeout; it did not look like it.
- Banking logs two warnings per transfer: `IDEMPOTENCY_STORE_UNAVAILABLE operation=claim` and `operation=storeResult` (1101 lines).
- **Rate limiter fails open:** notification-service logs `RATE_LIMIT_REDIS_UNAVAILABLE ... action=ALLOW`, the counter `ratelimit_redis_unavailable_total` rises (119), and the alerts are saved as **SENT** instead of SUPPRESSED. In the SENT vs SUPPRESSED panel, SUPPRESSED drops and SENT rises for the outage.

**What happens to new transfers with an Idempotency-Key while Redis is down** (code, plus I tested each case by hand against the running service):

| Request | Result |
|---|---|
| new key | The Redis claim fails, which is treated as "Redis unavailable". The service checks the `transfers` table for the key, finds nothing, runs the transfer and returns **201**. The result cannot be stored in Redis (warning). |
| same key and same body again | The table lookup finds the earlier row: the original response is returned with **`Idempotent-Replay: true`**. Money moved once. Log: `IDEMPOTENCY_DB_BACKSTOP`. |
| same key, different body | **422** `IDEMPOTENCY_KEY_REUSED`. |
| same key, 4 requests at the same moment | All four got 201 and there is **exactly one** row. The database's unique index on the key is what keeps it at one. |

What is lost while Redis is down: the **409 "still being processed"** answer. Without Redis a duplicate that arrives at the same time simply waits for the account lock or the unique index, then gets the replay.
Rejected (422) results are replayed from the table too (from the code, not tested). After Redis is back, a retried key is answered from the table and stored in Redis again (from the code).

**Not sure / not tested**
- Banking's `/actuator/health` probably reports DOWN while Redis is down (the Redis health check is not disabled in banking, unlike in notification-service). It does not affect Prometheus, which scrapes `/actuator/prometheus`.
- Whether Redis keeps its keys across `docker stop` / `docker start`. It does not matter here.

### Experiment 4: Postgres stops for a moment

All three services use this one container (three databases), so all three are affected.

```powershell
docker stop paywatch-postgres
# wait 10 s for the short case, 60 s for the long one
docker start paywatch-postgres
```

**Observed, short outage (about 10 s, load of 500)**
- **9 of 500** requests got `500` "The operation failed and was rolled back. Nothing was changed." These were the requests in flight at the moment of the stop.
- All others, including requests that arrived during the outage, **waited** for a database connection and then succeeded. Slowest request 17 s.

**Observed, long outage (about 60 s, load of 700)**
- Waiting for a connection stops after **30 s** (the HikariCP default; our config does not set it). Then the client gets `500`: 21 of 700 failed. 9 were "operation failed and was rolled back", 12 were "Unexpected error" (no connection at all). Slowest request 30.8 s.
- After Postgres came back everything worked again **without restarting any service**: the pool reconnects by itself.
- A retry with the **same Idempotency-Key** during the outage also waited 30 s and got 500 (I never saw a 409). After recovery the same key was processed normally: 201, not a replay, because nothing had been committed.
- **No money lost:** the sum of the two accounts was unchanged, and checks B and C of the SQL returned no rows. The `FAILED` rows in `transfers` (18 in my run) are the audit trail of the rolled-back attempts. Not every 500 leaves a row: the "Unexpected error" ones fail before the attempt can be written.
- Other services: the outbox publisher logged `OUTBOX_PUBLISHER_ERROR` and `OUTBOX_PUBLISHER_BACKOFF` once or twice and carried on. Notification and reconciliation consumers logged `EVENT_RETRY` (one to three times) and then succeeded: **nothing was dead-lettered** (`dead_lettered_events_total` stayed 0).
- Reconciliation opened 52 `MISSING_EVENT` discrepancies while the consumers caught up and **resolved all of them** on the next run.

**From the code, not tested**
- If the outage is longer than the consumers' retries can wait (3 retries, each can wait up to 30 s for a connection, about 2 minutes), a record would be **dead-lettered** and its event never stored. Its `MISSING_EVENT` would then stay open, because nothing replays the dead-letter topic yet.
- A reconciliation run that cannot start because the database is down logs `RECON_RUN_FAILED` without a run id. I did not see it in a 60 s outage (runs are 60 s apart and each waits up to 30 s).
- Watch *HikariCP connections*: active goes to the maximum and the rest wait.

## 6. After every experiment

1. Wait until *Outbox unpublished* is 0 and consumer lag is 0.
2. Run sections A to D of `scripts/verify-after-load.sql` and the cross-database counts in section E.
3. Expect `MISSING_EVENT` discrepancies that resolve themselves within one or two reconciliation runs. Anything still OPEN after 2 to 3 minutes needs a look.
4. Check `dead_lettered_events_total` (panel *Dead-lettered records*): it should still be 0.
