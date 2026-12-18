# PayWatch Online Banking

A **personal learning project** to practise the domain of banking alerts and reconciliation (double-entry ledger, money transfers,
event-driven notifications, ledger-versus-event checks) with Kafka, Redis and Spring Boot microservices. It is **not a production
system and not any employer's code**; all data is made up and every password is one you set yourself.

Four Java services (API gateway, banking, notification, reconciliation), each with its own Postgres database, talk to each other
through REST and Kafka events. A React web UI with a customer area and an admin console sits in front, and Prometheus, Grafana,
Loki and Jaeger show what the system is doing. Everything starts with one `docker compose` command.

## Features

- **Double-entry ledger**: every deposit and transfer is a balanced journal entry; DB constraints and triggers guard it.
- **Transfers with idempotency**: `Idempotency-Key` header, Redis `SET NX` plus a stored response for replays, DB unique index as backstop.
- **Transactional outbox**: the event row is written in the same transaction as the transfer; a scheduled publisher sends it to Kafka (`FOR UPDATE SKIP LOCKED`).
- **Kafka consumers with a dead-letter topic**: notification-service de-duplicates by `eventId`, acks after the DB commit, retries 3x, then `transfers.completed.DLT`. Redis rate limit per recipient.
- **Reconciliation job**: compares the stored events with banking's ledger every 60 s (or on demand) and records `MISSING_EVENT`, `PHANTOM_EVENT`, `MISMATCH`, `UNBALANCED_LEDGER`, `BALANCE_DRIFT`; discrepancies resolve themselves when fixed.
- **JWT login and ownership checks**: BCrypt passwords, HS256 tokens (30 min), customers see only their own accounts, admin sees all.
- **API gateway**: Spring Cloud Gateway with token validation, per-IP Redis rate limiting, circuit breaker with a 503 fallback, CORS, correlation ids.
- **React UI** (`ui/`): customer area (dashboard, send money, statements, demo promo pages) and admin console (reconciliation, transfers, notifications, accounts, system checks).
- **Observability**: Prometheus metrics and alert rules, Grafana dashboards, central logs in Loki (via Alloy), distributed traces in Jaeger that follow a transfer through the outbox into Kafka.
- **Docker Compose**: one multi-stage Dockerfile per service and a compose profile `app` that runs the whole stack.

Planned, **not built yet**: CI pipeline, Kubernetes manifests, AI spending insights.

## Architecture

```mermaid
flowchart LR
  UI["React UI (nginx :3001)"] --> GW["api-gateway :8000"]
  GW -->|REST| BANK["banking-service :8081"]
  GW -->|REST| NOTIF["notification-service"]
  GW -->|REST, admin only| RECON["reconciliation-service :8083"]
  GW --- REDIS[("Redis :6379")]
  BANK --- REDIS
  NOTIF --- REDIS
  BANK --> PG1[("Postgres: banking_db")]
  NOTIF --> PG2[("Postgres: notification_db")]
  RECON --> PG3[("Postgres: recon_db")]
  BANK -->|outbox publisher| KAFKA{{"Kafka: transfers.completed"}}
  KAFKA --> NOTIF
  KAFKA --> RECON
  KAFKA -.->|after 3 retries| DLT{{"transfers.completed.DLT"}}
  RECON -->|internal read-only REST| BANK
  subgraph Observability
    PROM["Prometheus :9090"] --> GRAF["Grafana :3000"]
    LOKI["Loki :3100"] --> GRAF
    JAEGER["Jaeger :16686"]
  end
  GW -. metrics, logs, traces .-> PROM
  BANK -. metrics, logs, traces .-> PROM
  NOTIF -. metrics, logs, traces .-> PROM
  RECON -. metrics, logs, traces .-> PROM
```

## Ports

| Port | What |
|---|---|
| 3001 | Web UI (nginx container). `npm run dev` in `ui/` uses 5173 |
| 8000 | API gateway: the only entry point for the UI and API clients |
| 8081 | banking-service (Swagger UI at `/swagger-ui.html`) |
| 8182-8185 | notification-service containers (8082 stays free for a host-run copy) |
| 8083 | reconciliation-service |
| 8080 | Kafka UI |
| 9092 | Kafka (host listener) |
| 5432 | Postgres (`banking_db`, `notification_db`, `recon_db`) |
| 6379 | Redis |
| 9090 | Prometheus |
| 3000 | Grafana |
| 3100 | Loki |
| 16686 | Jaeger UI |

## Run it locally

**Prerequisites:** Docker Desktop (with Compose v2). For tests and host-run services also JDK 17+ and Maven; for the UI Node 18+.
Developed on Windows 11; the compose file also mounts `./logs` for the log pipeline.

1. Create your settings file and **set your own values** (the file is git-ignored):
   ```
   cp infra/.env.example infra/.env
   ```
   Replace every `change-me-...` value in `infra/.env`. Generate the JWT secret with `openssl rand -hex 32`
   (PowerShell: `-join ((1..32) | ForEach-Object { '{0:x2}' -f (Get-Random -Maximum 256) })`).
2. Start everything (first build takes a few minutes):
   ```
   cd infra
   docker compose --profile app up -d --build
   docker compose ps
   ```
   To start only the infrastructure (Kafka, Postgres, Redis, Kafka UI, Prometheus, Grafana, Loki, Alloy, Jaeger) leave out `--profile app`.
3. Open:
   - UI: http://localhost:3001
   - Swagger (banking): http://localhost:8081/swagger-ui.html
   - Grafana: http://localhost:3000 (dashboards "PayWatch Overview", "PayWatch Logs"; the local-only login is set in `infra/docker-compose.yml`)
   - Jaeger: http://localhost:16686, Kafka UI: http://localhost:8080, Prometheus: http://localhost:9090
4. **Sign in.** Username `admin` with the value you set as `PAYWATCH_ADMIN_PASSWORD`. A fresh database has no customers: in the admin
   console go to *Accounts*, **Add customer** (name, email, initial password), then **Open account** with an initial deposit.
   A customer signs in with their email and the password the admin chose (or `PAYWATCH_DEMO_PASSWORD` for customers created without one).

Stop with `docker compose --profile app down` (data volumes are kept). Details: [docs/docker.md](docs/docker.md).

Run the tests: `mvn test` (needs Docker for Testcontainers; stop the compose stack first if memory is tight) and `cd ui && npm ci && npm test`.

## Try it

Sign in as admin, create two customers with an account each and fund one (UI or Swagger). Then:

1. **Send a transfer.** Sign in as the customer who has money, *Send money*, confirm. Watch the transfer appear in the admin
   *Transfers* page, the notification in *Notifications*, and the trace in Jaeger (admin pages link to it).
   API version (the same key replays the same result instead of paying twice):
   ```
   TOKEN=...   # token from POST /api/v1/auth/login
   curl -s -X POST http://localhost:8000/api/v1/transfers -H "Authorization: Bearer $TOKEN" \
        -H "Content-Type: application/json" -H "Idempotency-Key: try-1" \
        -d '{"fromAccount":"ACC-1001","toAccount":"ACC-1002","amount":5.00}'
   ```
   Run it twice: the second answer carries `Idempotent-Replay: true` and the balance moves once.
2. **Run reconciliation.** Admin console, *Reconciliation*, **Run now** (or `POST /api/v1/reconciliation/run`). A healthy system shows no open discrepancies.
3. **Stop banking and watch it recover.**
   ```
   docker compose stop banking-service      # in infra/
   ```
   The gateway answers `503` quickly (circuit breaker). In the UI, *Send money* retries with the **same** Idempotency-Key and tells the customer
   it is still trying. `docker compose start banking-service`, and the payment completes exactly once.

## Design decisions

- **Transactional outbox**: publishing to Kafka inside the transfer would risk a committed transfer with no event (or the reverse). The event row is written in the same DB transaction and published afterwards, at-least-once. See [docs/outbox.md](docs/outbox.md).
- **Idempotency key**: a client that retries after a timeout must not pay twice. Redis makes the common case fast; a unique index in Postgres is the safety net if Redis is down.
- **Dead-letter topic**: a poison message is retried 3 times, then parked on `transfers.completed.DLT` so it cannot block the partition. Consumers de-duplicate by `eventId` because delivery is at-least-once.
- **Reconciliation grace window**: very recent transfers are skipped (a short grace period) so an event still travelling through Kafka is not reported as missing.
- **Gateway as the single entry**: one place for token checks, rate limits, the circuit breaker and correlation ids; internal endpoints (reconciliation's data feed) are not routed.
- **Ownership checks in banking**: the gateway only checks that the token is valid; banking decides who may see which account, so the rule cannot be bypassed by calling the service directly.

## Known limitations

This is a learning project; see [docs/security.md](docs/security.md) for the full list.

- One Postgres instance and one Kafka broker; no replication or failover.
- HS256 with one shared secret between gateway and banking; no refresh tokens, no logout or revocation (tokens live 30 min).
- Internal endpoints (banking's `/api/v1/reconciliation/**`) and the notification/reconciliation services themselves do not check tokens; they rely on network isolation.
- Ownership of notifications is not checked: any signed-in user can read any account's notifications through the gateway.
- Nothing replays the dead-letter topic automatically.
- No TLS locally; the UI keeps its token in `sessionStorage` (an XSS bug could read it).
- The local Grafana and Postgres logins are simple development values; do not expose these ports to a network.
- Demo promo pages in the UI (loans, deposits, offers) are labelled demo content and calculate in the browser only.

## Documentation

[architecture](docs/architecture.md) · [security](docs/security.md) · [API gateway](docs/api-gateway.md) · [outbox](docs/outbox.md) ·
[notification-service](docs/notification-service.md) · [reconciliation-service](docs/reconciliation-service.md) ·
[observability](docs/observability.md) · [Docker](docs/docker.md) · [load and failure testing](docs/load-testing.md) ·
[web UI](docs/ui.md) · [UI flow walkthrough](docs/ui-flow-walkthrough.md)

## License

MIT, see [LICENSE](LICENSE).
