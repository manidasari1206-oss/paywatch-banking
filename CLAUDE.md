# PayWatch Online Banking

A personal learning project (not production) to learn Kafka, Redis and Spring Boot microservices for backend interviews.

## Architecture
Services:
- **gateway** - single entry point, routes REST calls to services.
- **banking-service** - customers, accounts, GL ledger, fund transfers, outbox.
- **notification-service** - consumes events and sends notifications.
- **reconciliation-service** - consumes events and checks ledger consistency.
- **ai-insights** (optional) - spending insights.

Each service owns its own Postgres database (banking_db, notification_db, recon_db). Services communicate through Kafka events; clients reach services over REST via the gateway.

## Conventions
- Java 17: compile with `--release 17` (the installed JDK is newer).
- Spring Boot 3.x, Maven multi-module.
- Base package `com.paywatch.<service>`.
- NO Lombok.
- Flyway for database migrations.
- Constructor injection.
- A `correlationId` on every request and every Kafka message.

## Working rules
- Build one phase at a time and stop after each phase; do not build ahead.
- After each phase, give a short plain-language summary of what was created and how the parts connect.
- Keep code simple and readable; add brief comments only where the reason is not obvious.

## Phase status
- Phase 0 (infra, parent pom, docs): DONE
- Phase 1 (banking-service: customers, accounts, GL ledger, deposits, transfers, logging): DONE - 28 tests pass, runs on :8081 (`mvn spring-boot:run -pl banking-service -Dspring-boot.run.profiles=local`)
- Step 2A (idempotency for POST /transfers: Idempotency-Key header, Redis SET NX + stored replay, DB unique-index backstop): DONE - 41 tests pass. Needs paywatch-redis on 6379 at runtime; still works without it (DB only)
- Step 2B (transactional outbox + Kafka publisher: outbox_events written in the transfer transaction, @Scheduled publisher with SKIP LOCKED, topic transfers.completed x3 keyed by from account, gauge outbox.unpublished.count): DONE - 46 tests pass. Delivery is at-least-once: consumers must de-duplicate by eventId. Needs paywatch-kafka (localhost:9092); without it transfers still work and events wait in the outbox. See docs/outbox.md
- Step 2C (notification-service :8082: consumes transfers.completed, manual ack after DB commit, processed_events de-duplication by eventId, retries 3x1s then transfers.completed.DLT, GET /api/v1/notifications): DONE - 10 tests pass. Needs paywatch-kafka + paywatch-postgres (notification_db). See docs/notification-service.md
- Step 2D (Redis rate limiting in notification-service: max N alerts per recipient account per minute, key rate:notif:{account}:{epoch minute} INCR + EXPIRE 60, over the limit saved as SUPPRESSED, duplicates checked first so they use no quota, fails open if Redis is down; ?status= filter on GET /api/v1/notifications): DONE - 15 tests pass. Limit notification.rate-limit.max-per-minute (5, local profile 3). Uses paywatch-redis on 6379 but works without it
- Step 3 (reconciliation-service :8083 on recon_db: stores transfers.completed events idempotently, runs every 60 s or POST /api/v1/reconciliation/run, compares with banking-service INTERNAL read-only endpoints /api/v1/reconciliation/transfers + /ledger-summary; MISSING_EVENT, PHANTOM_EVENT, MISMATCH, UNBALANCED_LEDGER, BALANCE_DRIFT; auto-resolve; banking down = FAILED run, no changes): DONE - 10 recon tests + 2 new banking tests pass. Local profile: grace 20 s, min transfer id 10. See docs/reconciliation-service.md
- Step 4A (metrics: micrometer-registry-prometheus in all 3 services, /actuator/prometheus, tag application=<service>; custom counters/gauges for transfers, outbox, idempotent replays, notifications, dead-lettered, rate-limit Redis outage, recon runs, open discrepancies; Prometheus :9090 (5 s scrape of host.docker.internal:8081-8083, alert rules in infra/prometheus/alerts.yml) + Grafana :3000 with provisioned "PayWatch Overview" dashboard, named volumes): DONE - banking 51 tests, notification 16, recon 11 pass. Start: `docker compose up -d prometheus grafana` in infra/, restart the 3 services. See docs/observability.md
- Step 4B (central logs: Loki :3100, filesystem, 7-day retention + Grafana Alloy tailing C:\paywatch\logs\*.log read-only; labels only service and level; Grafana Loki datasource + "PayWatch Logs" dashboard with correlationId text box): DONE - no Java changes. Start: `docker compose up -d loki alloy` and `docker compose restart grafana` in infra/. banking-service must be started with `-Dspring-boot.run.workingDirectory=C:/paywatch` or its logs go to banking-service\logs, which Alloy does not read. See docs/observability.md
- Step 4C (tracing: Micrometer Tracing + OpenTelemetry, OTLP HTTP to Jaeger :4318, UI :16686, in-memory; Spring Kafka observation; outbox_events.traceparent (V6) keeps the async publish in the transfer's trace; correlationId tag on server spans; Grafana Jaeger datasource): DONE - banking 53 tests, notification 16, recon 11 pass. Export only with the local profile. Start: `docker compose up -d jaeger` in infra/, restart the 3 services. See docs/observability.md
- Step 5 (load and failure testing helpers, no service changes: scripts/load-test.ps1 with -Mode mixed|hotspot, runspace-pool parallelism, prints status counts, throughput, p50/p95/p99/max; scripts/verify-after-load.sql for DBeaver (balances, ledger, outbox, cross-database counts); docs/load-testing.md with 4 failure experiments - Kafka, notification-service, Redis, Postgres - observed on a throwaway stack): DONE. Run: `powershell -NoProfile -ExecutionPolicy Bypass -File C:\paywatch\scripts\load-test.ps1 -Mode mixed -Total 200 -Concurrency 10`. See docs/load-testing.md
- Step 6 (Docker packaging: a multi-stage Dockerfile per service (Maven build with BuildKit cache, layered jar, JRE 17 alpine, non-root, MaxRAMPercentage, HEALTHCHECK), compose profile `app` in infra/docker-compose.yml, Spring profile `docker` (postgres, kafka:29092, redis, jaeger by container name), DB password from git-ignored infra/.env (infra/.env.example is committed), Prometheus switch via PROMETHEUS_CONFIG (prometheus.yml = host-run, prometheus-docker.yml = containers), container logs bind-mounted to C:\paywatch\logs so Alloy is unchanged): DONE - no Java changes, all tests pass (53/16/11). Published ports: banking 8081, reconciliation 8083, notification 8182-8185 (so it can be scaled; 8082 stays free for host-run). Start: copy infra/.env.example to infra/.env, stop host-run services, `docker compose --profile app up -d --build` in infra/. See docs/docker.md
- Step 7 (api-gateway :8000, Spring Cloud Gateway reactive, new module `api-gateway`: routes banking (customers, accounts incl. deposits, transfers, ledger), notification (/notifications) and reconciliation ONLY /run /runs /discrepancies (banking's internal /api/v1/reconciliation/transfers + /ledger-summary are 404 through the gateway); X-Correlation-Id created/forwarded/returned; Redis RequestRateLimiter per IP and route (POST /transfers 2/s burst 5, reads 20/s burst 40, 429 ProblemDetail, fails OPEN if Redis is down); connect 2 s, response 45 s; Resilience4j breaker on banking with 503 ProblemDetail fallback; CORS for localhost:5173 and :3001; metrics (both prometheus configs, "API gateway" dashboard row), tracing (gateway span is the root of the trace), logs/api-gateway.log; profiles local (localhost:8081/8082/8083) and docker (container names, lb://notification-service over Docker DNS), Dockerfile + compose profile `app` port 8000): DONE - gateway tests pass, existing services unchanged (53/16/11). Host-run: `mvn -pl api-gateway spring-boot:run -Dspring-boot.run.profiles=local`; containers: `docker compose --profile app up -d --build` in infra/. Restart Alloy once (`docker compose restart alloy`) so gateway log lines get a level label. See docs/api-gateway.md
- Phase 2 (rest): not started
