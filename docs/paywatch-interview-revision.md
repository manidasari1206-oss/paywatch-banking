# PayWatch: Interview Revision Guide

Personal learning project: a mini online-banking platform built to practise the domain of banking alerts, ledgers and reconciliation. It is not a production system and not any employer's code.

How to use this file: read sections 1 to 3 once, then use sections 12 to 15 (limits, edge cases, Q&A) as the night-before revision. Numbers marked "measured" came from my own runs on a laptop.

---

## 1. The 30-second pitch

> PayWatch is a mini bank. Customers send money between accounts. Every transfer is a double-entry ledger posting, protected by an idempotency key, and written together with an outbox event in one database transaction. The outbox publishes to Kafka, where a notification service sends alerts and a reconciliation service independently checks that every completed transfer has a matching event and that ledger balances agree. Everything sits behind an API gateway with JWT login, rate limiting and a circuit breaker, with a React UI for customers and admins, and full observability (metrics, logs, traces).

Honest framing for interviews: "I built it to practise patterns I use at work in the banking domain: alerts, batch and reconciliation, Kafka, Redis. It is my own project, built locally with Docker."

Tech: Java 17, Spring Boot 3.3.5, PostgreSQL, Kafka, Redis, Spring Cloud Gateway, React + TypeScript + Vite, Docker Compose, Prometheus, Grafana, Loki + Alloy, Jaeger (OpenTelemetry).

---

## 2. Architecture

```
Browser (React UI, :3001)
   |  HTTPS in prod, HTTP locally; JWT in Authorization header
   v
API Gateway (:8000)  -- JWT check, rate limit (Redis), circuit breaker, correlation id, CORS
   |-- banking-service (:8081)         ledger, transfers, auth, idempotency, outbox
   |-- notification-service (:8082)    consumes events, saves alerts, rate-limits per account
   '-- reconciliation-service (:8083)  consumes events + calls banking, finds discrepancies

banking --(outbox publisher)--> Kafka topic transfers.completed --> notification (own consumer group)
                                                              '--> reconciliation (own consumer group)
Failed messages --> transfers.completed.DLT (dead letter topic)

Data:  Postgres (banking_db, notification_db, recon_db, one server)   Redis (idempotency, rate limits)
Observability: Prometheus + Grafana (metrics), Loki + Alloy (logs), Jaeger (traces)
```

Ports (host): UI 3001 (dev server 5173), gateway 8000, banking 8081, notification 8082 (containers 8182 and up when scaled), reconciliation 8083, Kafka external listener 9092 (internal 29092 between containers). The README has the full table.

Containers talk to each other by service name on Docker's internal network. Only the published ports are reachable from the PC. The browser calls `localhost:8000` because the JavaScript runs on the PC, not inside a container.

Databases (separate database per service, same Postgres server): `banking_db`, `notification_db`, `recon_db`. Services never read each other's database.

---

## 3. Core concepts, one line each

| Concept | In PayWatch |
|---|---|
| Double-entry ledger | Every transfer is a balanced journal entry (debits = credits). `journal_lines` is append-only. `accounts.balance` is a copy; the ledger is the source of truth. |
| Idempotency | Same `Idempotency-Key` returns the stored answer instead of moving money twice. |
| Transactional outbox | The event row is written in the same DB transaction as the transfer, so "money moved" and "event exists" can never disagree. |
| At-least-once delivery | Kafka may deliver an event twice, so consumers dedupe. |
| Idempotent consumer | `processed_events` table written in the same transaction as the business write. |
| Dead letter topic | Poison messages are copied to `transfers.completed.DLT` so a partition never blocks. |
| Reconciliation | An independent job compares banking's records with received events and the ledger. |
| Rate limiting | Redis counters: per recipient for alerts, per client IP (token bucket) at the gateway. |
| Circuit breaker | Gateway stops calling banking when it keeps failing and answers 503 fast. |
| JWT | Signed login token (HS256, 30 min) checked by the gateway and again by banking. |

---

## 4. Flow A: sending money (synchronous part)

1. UI: "Confirm and send" creates ONE idempotency key per click (`crypto.randomUUID()`), then `POST /api/v1/transfers` with header `Idempotency-Key` and `Authorization: Bearer <jwt>`.
2. Browser sends a CORS preflight (`OPTIONS`) first; the gateway answers it.
3. Gateway: adds `X-Correlation-Id`, validates the JWT (401 if bad), applies the transfer rate limit (2/s, burst 5 per IP, else 429), forwards to banking through the circuit breaker.
4. Banking `JwtAuthFilter` verifies the token again; `AccessPolicy` checks that `fromAccount` belongs to the caller (403 otherwise).
5. `IdempotentTransferHandler`: claims the key in Redis (`idem:transfer:{key}`, 24 h). Existing key with a stored answer: replay it (`Idempotent-Replay: true`). Same key with a different body (hash of from, to, amount): 422. Same key still being processed: 409. Otherwise process.
6. `TransferService` then `TransferProcessor`, in ONE database transaction:
   - validate, then lock both account rows (lowest account id first, to avoid deadlocks);
   - check balance (insufficient funds ends as a REJECTED transfer with an error response);
   - post the balanced journal entry (`LedgerService.postEntry`);
   - update both balances;
   - save the transfer row (with the idempotency key and request hash);
   - write the `outbox_events` row.
7. The answer is stored in Redis, 201 returns. The Postgres unique constraint on the idempotency key is the backstop if Redis is down or loses the key.
8. If banking is down: the gateway breaker answers 503 with `Retry-After: 10` and "retry with the SAME Idempotency-Key". The UI retries up to 3 times with the same key (502, 503, 504, timeout, network). It never retries 4xx or 429, and a 401 ends the session.

Log events to search for one transfer: `TRANSFER_REQUESTED`, `VALIDATION_PASSED`, `ACCOUNTS_LOCKED`, `BALANCE_CHECKED`, `JOURNAL_POSTED`, `BALANCES_UPDATED`, `OUTBOX_EVENT_CREATED`, `TRANSFER_COMPLETED`, `IDEMPOTENCY_KEY_STORED`, `HTTP_REQUEST`. Replays log `IDEMPOTENT_REPLAY`.

---

## 5. Flow B: outbox to Kafka (asynchronous part)

- `OutboxPublisher` polls about every second with `FOR UPDATE SKIP LOCKED` (several publishers never take the same rows), sends to `transfers.completed`, waits for the broker acknowledgement, then sets `published_at`.
- Events carry a Kafka key, so events with the same key stay in one partition (per-key ordering).
- If sending fails: attempts and `last_error` are updated and the retry delay grows (exponential, capped near 30 s). Log `OUTBOX_PUBLISH_FAILED`; on success `OUTBOX_PUBLISHED`.
- Metric `outbox.unpublished.count` (gauge). Alert `OutboxBacklog` fires when it stays above 0 for 2 minutes.
- Tracing: the outbox row stores the `traceparent`, so the late publish still belongs to the original trace.
- Why it matters: if you published to Kafka inside the request and Kafka was down, you would either lose the event or fail a transfer that already moved money. The outbox removes that dual-write problem.

## 6. Flow C: notification consumer

- Listener (own consumer group) with manual acknowledgement after the DB commit (`enable-auto-commit=false`, `manual_immediate`) = at-least-once.
- Per event, in one transaction: insert into `processed_events` (duplicate event id means skip), save a DEBIT alert for the sender and a CREDIT alert for the receiver.
- Rate limit per recipient account per minute: Redis key `rate:notif:{account}:{epochMinute}`. Limit 5 by default (3 in local and docker profiles). Over the limit the alert is saved as SUPPRESSED (not an error, the transfer is unaffected). Redis down: fail open (alerts still go).
- Weakness to mention: fixed window allows a burst across a minute boundary; a sliding window would fix it.

## 7. Flow D: reconciliation

Two input paths:
1. Kafka listener (group `reconciliation-service`) stores every event in `received_events` (`INSERT ... ON CONFLICT (event_id) DO NOTHING`).
2. A scheduled run (`@Scheduled(fixedDelay = 60000)`, also a manual "Run now" button, `POST /api/v1/reconciliation/run`) calls banking over REST (`BankingClient`, 2 s connect, 5 s read, pages of 500) for completed transfers older than a grace window, compares them with `received_events`, and asks banking for a ledger summary.

Grace window: transfers newer than `now - grace` are ignored, because their event may still be in flight. Grace is 20 s locally and 120 s by default.

Checks: MISSING_EVENT (transfer with no event), PHANTOM_EVENT (event with no transfer), MISMATCH (fields differ), UNBALANCED_LEDGER (debits not equal credits), BALANCE_DRIFT (account balance column differs from the sum of its journal lines).

Behaviour: discrepancies are de-duplicated by key and automatically marked RESOLVED when no longer found. If banking is down, the run is marked FAILED (`BankingUnavailableException`) and nothing else changes. Overlapping runs: 409 or `RECON_RUN_SKIPPED`. Only run rows and discrepancies are stored in `recon_db`; the fetched transfers live in memory for the run.

Scope to state clearly: it compares banking's list with its own received events. It does not compare notification data. Each consumer group fails independently.

Limit: each run re-checks everything from `min-transfer-id`. The scalable version uses a watermark or time window.

## 8. Kafka as used here

- Topic `transfers.completed`, 3 partitions (verified: two notification instances split them 2 + 1).
- Consumer groups each keep their own offset (bookmark), so one group's failure never affects another.
- `auto-offset-reset=earliest`. Committed offset = bookmark; lag = how far behind.
- Retry: `FixedBackOff` 1 s, 3 retries (up to 4 deliveries). `InvalidEventException` (bad JSON) is non-retryable and goes straight to the DLT.
- DLT: `transfers.completed.DLT` gets a copy with `kafka_dlt-*` headers (original topic, partition, offset, group, exception, stack trace). The original message stays in the main topic. `setCommitRecovered(true)` moves the bookmark past it so the partition does not block. The DLT has no consumer, so nothing replays it yet (known gap).
- Scaling: a message goes to exactly one instance per group; per-key order is kept; more instances than partitions leaves some idle.

---

## 9. Security (Step 9)

Login: `POST /api/v1/auth/login` (public, 5/s burst 10 per IP). Banking checks the BCrypt hash in `app_users` and returns an HS256 JWT valid for 30 minutes. Claims: sub (user id), role (CUSTOMER or ADMIN), customerId, iat, exp. Same generic error for unknown user and wrong password. Libraries: nimbus-jose-jwt (HS256 only, so `alg: none` is refused), spring-security-crypto for BCrypt.

Two checkpoints:
- Gateway `JwtAuthGlobalFilter`: no or bad or expired token gives 401; CUSTOMER on `/reconciliation/**` gives 403.
- Banking `JwtAuthFilter` verifies again (zero trust; port 8081 is reachable directly), fills `AuthContext`, and `AccessPolicy` enforces ownership.

401 = I do not know who you are. 403 = I know you, but you may not do this.

Who may call what: admin only for customer list, create customer, all-transfers list, deposits, trial balance, reconciliation. Owner or admin for customer details, own accounts, statements, opening an account (initial deposit admin only). Transfers: `fromAccount` must be yours. `GET /accounts/{n}` for someone else's account returns only account number, holder name and currency (no balance), which lets Send money verify a recipient.

New customers: admin `POST /customers` creates the customer and login in one transaction. One customer can own many accounts (`accounts.customer_id`); new accounts start at 0 and are funded only by the cash deposit (a balanced journal entry).

UI side: token in sessionStorage, added by `authHeaders()`; a 401 clears the session and shows "Your session has expired"; a 403 shows a friendly message; the transfer retry loop treats 401 as final.

CORS: the UI (:3001) and gateway (:8000) are different origins, so the gateway allows `localhost:3001` and `:5173`, allows the `Authorization` header, and exposes `X-Correlation-Id`, `Retry-After` and `Idempotent-Replay` to the browser. CORS is enforced by the browser only.

Production version: identity provider (Keycloak, Auth0) with OAuth2/OIDC + PKCE, RS256 with JWKS and key rotation, short access token plus refresh token (in an HttpOnly, Secure, SameSite cookie), access token in memory, TLS everywhere, mTLS or client-credentials tokens between services, secrets in a secrets manager, MFA and lockout.

Cookie vs sessionStorage in one line: sessionStorage is stolen by XSS but immune to CSRF; an HttpOnly cookie cannot be read by scripts but is sent automatically, so it needs SameSite or a CSRF token.

---

## 10. Observability

- Metrics: Micrometer to Prometheus; Grafana dashboard "PayWatch Overview" (10 panels); alert rules (OutboxBacklog, ReconRunFailed, OpenDiscrepancies, ServiceDown, and later GatewayRateLimiterWithoutRedis). Alert states Inactive, Pending, Firing; no Alertmanager.
- Logs: structured `event=... key=value` lines with `[correlationId] [eventId]` in the pattern; Alloy ships `logs/*.log` to Loki with labels `service` and `level` only. correlationId is searched with `|= "<id>"`, not a label.
- Traces: Micrometer Tracing to Jaeger. Trace context travels in HTTP and Kafka headers. Search service `api-gateway` or `banking-service`, tag `correlationId=<id>`.
- Correlation id: created by the gateway if missing, returned on every response, in every log line.

---

## 11. Results I measured

- Load: 200 transfers, concurrency 10, between two accounts: 200 of 200 returned 201, about 12.6/s, p50 264 ms, p95 3.5 s, p99 6.5 s, max 7.9 s. The tail comes from queueing on the row locks of the same two accounts (roughly 80 ms each, serialised). After the run balances were back to the starting values, no account had balance different from its ledger, total debits equalled total credits, the outbox had 0 unpublished rows, `received_events` matched the transfers, and there were no open discrepancies.
- Failure experiments: Kafka down (outbox climbs, attempts grow, publishes after recovery, reconciliation shows a temporary MISSING_EVENT that resolves); notification down (lag builds, drains after restart); Redis down (slower, fail-open, idempotency falls back to the DB: new key 201, replay returns the stored response, 4 simultaneous requests with one key produced one row; only the 409 "in progress" answer is lost); Postgres down (10 s outage: 9 of 500 requests got 500; 60 s: waits of about 30 s then 500).
- Tests: banking 65, notification 16, reconciliation 11, gateway 34, UI 87 (Vitest). Integration tests use Testcontainers.

---

## 12. Known limitations (say them before they ask)

- Single Postgres (no replica) and a single Kafka broker.
- HS256 with one shared secret; no refresh token, no logout revocation; token in sessionStorage (XSS risk); HTTP locally, no TLS.
- Banking's internal endpoints used by reconciliation are unauthenticated; they are blocked at the gateway and rely on network isolation.
- Notification reads need a valid token but do not check account ownership.
- Nothing replays the dead letter topic yet; a Postgres outage longer than the retry window dead-letters events and leaves a MISSING_EVENT open.
- Reconciliation rescans from `min-transfer-id` every run (no watermark).
- Fixed-window notification limiter; gateway limiter fails open when Redis is down.
- No Redis read cache (cache-aside) yet. Kubernetes manifests and CI are planned, not built.
- Banking's `/actuator/health` includes Redis, so it shows unhealthy when Redis is down.
- Demo passwords and local `.env`; one bank for all accounts (no IFSC or bank fields).

## 13. Edge cases to be ready for

1. Double click on Send: one key per click, so a duplicate click replays; a new click is a new key.
2. Same key, different body: 422.
3. Request still running when the same key arrives: 409.
4. Redis down mid-transfer: DB unique constraint is the backstop.
5. App crashes after the DB commit but before the response: the client retries with the same key and gets the stored answer.
6. Consumer crashes after the DB commit but before the Kafka ack: event is redelivered and `processed_events` makes it a no-op.
7. Poison message (bad JSON): straight to the DLT, partition keeps moving.
8. Two transfers on the same pair of accounts at once: row locks, lowest id first, no deadlock; latency grows (measured above).
9. Insufficient balance: the transfer is REJECTED and no money moves.
10. Event arrives after the reconciliation run started: grace window avoids false MISSING_EVENT.
11. Banking down during reconciliation: run FAILED, nothing changed.
12. Notification burst to one account: extra alerts SUPPRESSED.
13. Token expired mid-session: 401 and redirect to sign in; the idempotency key stays valid.
14. Customer edits an account number in the URL: 403 (IDOR protection).

---

## 14. LLD and HLD talking points

LLD (classes and patterns): controller, service, repository layers; DTO vs entity; `IdempotentTransferHandler` wraps `TransferService`; `TransferProcessor` owns the single transaction; `LedgerService.postEntry` guarantees balanced entries; `OutboxWriter` and `OutboxPublisher` split write and publish; `ReconciliationChecker` is pure logic (easy to test) and `DiscrepancyWriter` persists; filter chain for correlation id and JWT; RFC 7807 problem responses; Flyway migrations; Testcontainers. Patterns: transactional outbox, idempotent receiver, dead letter queue, circuit breaker, token bucket, repository, gateway.

HLD (how I would scale it):
- Stateless services behind a load balancer; scale notification up to the partition count.
- Postgres: primary plus read replicas (statements and reports read from replicas); later partition or shard by account id; connection pool sizing.
- Kafka: 3+ brokers, replication factor 3, `min.insync.replicas=2`, more partitions keyed by account.
- Redis: cluster or managed with failover; idempotency TTL and memory sizing.
- Hot accounts: the lock contention seen in the load test; mitigation is per-account queueing or batching.
- Reads: cache-aside for balances and statements; CQRS read model for statements.
- Reconciliation: move to a watermark, run per time window, parallelise by partition of account ids.
- Operations: Kubernetes (Deployments, HPA, readiness and liveness probes, Secrets), CI pipeline, Alertmanager, SLOs on p99 and outbox lag, DLT replay tool.

---

## 15. Interview Q&A

1. **Why an outbox?** To avoid the dual-write problem: the money movement and the event commit atomically; the publisher retries until Kafka acknowledges.
2. **Exactly-once?** No: at-least-once delivery plus idempotent consumers gives effectively-once processing.
3. **How do you stop a double debit?** Client idempotency key stored in Redis, with a DB unique constraint as backstop, plus a request hash to reject key reuse with a different body.
4. **What if Redis dies?** Idempotency falls back to the DB, rate limiters fail open (logged and alerted), only the 409 in-progress answer is lost.
5. **Why Kafka and not REST to notification?** Banking must not depend on notification being up; many consumers can read the same event; events can be replayed.
6. **How do you order events?** Events with the same Kafka key land in the same partition, so ordering holds per key; the choice of key (for example the account) decides what stays ordered. Kafka gives no ordering across partitions.
7. **What is a consumer group, and what happens when you scale?** Each group has its own offsets; within a group each partition goes to one instance; rebalance on join or leave.
8. **What does the DLT do and what is missing?** Isolates poison messages without blocking; I have no replay tool yet.
9. **Why reconciliation if you already have an outbox?** It is an independent check that catches bugs, lost events, manual DB changes and balance drift, the way banks run end-of-day controls.
10. **What is the grace window?** A delay so in-flight events are not reported as missing.
11. **How did you avoid deadlocks?** Lock accounts in a fixed order (lowest id first).
12. **Why double-entry?** Every movement is a balanced pair, so errors are detectable (debits must equal credits) and the ledger is auditable.
13. **p99 is 6.5 s, why?** Row-lock queueing when many transfers hit the same two accounts; spread across accounts and it drops; for hot accounts you would batch or queue.
14. **401 vs 403?** Unknown identity vs known identity without permission.
15. **Why check the JWT twice?** Defence in depth; banking is reachable without the gateway.
16. **Why not store passwords plainly?** BCrypt: slow and salted, so a stolen table is expensive to crack.
17. **What is CORS and who enforces it?** The browser; the server only declares which origins may read responses.
18. **Session vs JWT?** Sessions are stateful and revocable instantly; JWTs are stateless and suit gateways and microservices but are hard to revoke, so keep them short-lived with refresh tokens.
19. **Circuit breaker states?** Closed, open (fail fast with fallback), half-open (trial calls).
20. **How do services talk?** REST or gRPC when the answer is needed now; Kafka events for facts that happened; sagas for multi-step flows with compensation; secure with TLS, mTLS or client-credentials tokens and network policies.
21. **What would you change for production?** Identity provider with RS256 and refresh tokens, TLS, secrets manager, Postgres replicas, Kafka cluster, Kubernetes with probes and autoscaling, CI/CD, alerting with Alertmanager, DLT replay.

---

## 16. Resume bullets (personal project, honest wording)

Project line: **PayWatch: Online Banking Platform** (personal project) | Java 17, Spring Boot, Kafka, Redis, PostgreSQL, Docker, React

- Built a microservices mini-bank with a double-entry ledger and idempotent fund transfers (Redis key store with a database unique-constraint fallback), plus a transactional outbox publishing events to Kafka.
- Implemented idempotent consumers, retries and a dead-letter topic for alert generation, and a reconciliation service that detects missing, phantom and mismatched events and ledger balance drift.
- Added an API gateway (JWT validation, Redis rate limiting, circuit breaker, correlation IDs), role and ownership-based authorization, and a React/TypeScript UI with customer and admin consoles.
- Instrumented with Prometheus, Grafana, Loki and Jaeger; 200+ automated tests; load-tested 200 transfers at concurrency 10 with zero balance drift.

Shorter two-bullet version for a tight resume:
- Built PayWatch, a Spring Boot microservices mini-bank (ledger, idempotent transfers, transactional outbox, Kafka consumers with DLT, reconciliation job) with Redis, PostgreSQL and Docker Compose.
- Added JWT auth, API gateway (rate limiting, circuit breaker), React admin and customer UI, and Prometheus/Grafana/Loki/Jaeger observability; 200+ tests.

How to talk about it next to your HDFC/Oracle work: say the project mirrors the same problem areas (alerts, batch, reconciliation, caching, Kafka) so you could practise the design end to end, and be clear which parts you built yourself. Do not claim it is the production system.

---

## 17. Command cheat sheet (PowerShell, from `C:\paywatch\infra`)

```
docker compose --profile app up -d        # start everything
docker compose --profile app ps           # check health
docker compose --profile app stop         # stop, keep data
# never: docker compose down -v   (deletes the database volumes)
```

Maven runs from `C:\paywatch` (the parent pom). Use `curl.exe` or `Invoke-RestMethod` in PowerShell. If a port stays busy after Ctrl+C: `netstat -ano | findstr :8081` then `taskkill /PID <n> /F`. Stop the stack before Testcontainers tests (Docker Desktop memory is small).

Trace one request: copy the correlation id from the response header or the admin Transfers page, search Loki with `{service=~".+"} |= "<id>"`, and Jaeger with service `api-gateway` and tag `correlationId=<id>`.

Useful checks: Kafka UI for offsets and lag; DBeaver on `banking_db`, `recon_db`, `notification_db` (enable "Show all databases"); Grafana Explore needs the Loki data source selected for logs.

---

## 18. What is still to learn (separate tracks)

Kubernetes (manifests for this project: Deployments, Services, Ingress, ConfigMaps and Secrets, probes, HPA), CI/CD (GitHub Actions: build, test, build images), DSA, HLD and LLD practice problems. This project is the worked example for the first two.
