# API gateway (Step 7)

`api-gateway` is the single entry point for clients: **http://localhost:8000**. It is a Spring Cloud Gateway
(reactive, Netty) application, Spring Boot 3.3.5 with the Spring Cloud 2023.0.3 release train. It has no
database and holds no business logic: it routes, limits, labels and observes.

```
client ──► api-gateway :8000 ──► banking-service        :8081  (customers, accounts, deposits, transfers, ledger)
                            ├──► notification-service   :8082  (host-run) / 8182-8185 (containers, published)
                            └──► reconciliation-service :8083  (run, runs, discrepancies only)
```

The services themselves are unchanged and are still reachable directly on their own ports (needed by Prometheus,
by Kafka-side tooling and by reconciliation-service, which calls banking-service directly).

## Routes

Order matters: the first match wins.

| Route id | Matches | Goes to | Rate limit | Circuit breaker |
|---|---|---|---|---|
| `banking-auth` | `/api/v1/auth/**` (login) | banking-service | **login** bucket (5/s, burst 10) | yes |
| `banking-transfer-create` | `POST /api/v1/transfers` | banking-service | **transfers** bucket | yes |
| `banking` | `/api/v1/customers/**`, `/api/v1/accounts/**` (includes `/accounts/{n}/deposits` and `/statement`), `/api/v1/transfers/**` (GET by id) and the read-only lists `GET /api/v1/customers`, `GET /api/v1/customers/{id}/accounts`, `GET /api/v1/transfers` (added for the web UI, Step 8b, no gateway route change needed), `/api/v1/ledger/**` | banking-service | reads bucket | yes |
| `notification` | `/api/v1/notifications/**` | notification-service | reads bucket | no |
| `reconciliation` | `/api/v1/reconciliation/run`, `/runs`, `/discrepancies` | reconciliation-service | reads bucket | no |

Notes:
- There is no `/api/v1/deposits`: a deposit is `POST /api/v1/accounts/{accountNumber}/deposits`, so `/accounts/**` covers it.
- `/api/v1/ledger/**` (trial balance) was not in the brief; it is a real banking endpoint and a read-only report, so it is routed.
- Everything else, including `/api/v1/reconciliation/ledger-summary` and `/transfers`, is **404**.

### Targets

| | profile `local` (host-run gateway) | profile `docker` |
|---|---|---|
| banking | `http://localhost:8081` (`BANKING_URL`) | `http://banking-service:8081` |
| notification | `http://localhost:8082` (`NOTIFICATION_URL`) | `lb://notification-service` (all replicas, port 8082) |
| reconciliation | `http://localhost:8083` (`RECONCILIATION_URL`) | `http://reconciliation-service:8083` |

The brief said 8182 for notification in profile `local`. Host-run notification-service listens on **8082**; 8182 is only the
*published* port of the container (see docs/docker.md). So the default is 8082 and the variable covers the mixed case
(services in Docker, gateway on the host): `NOTIFICATION_URL=http://localhost:8182`.

## The internal endpoints decision

banking-service has `GET /api/v1/reconciliation/transfers` and `/ledger-summary`. They are read-only, have no
authentication, and exist only for reconciliation-service (which reaches banking directly, not through the gateway).
Exposing them to clients would publish every transfer and the whole ledger summary to anybody who can reach port 8000.

How the gateway keeps them out:
1. reconciliation-service owns `/api/v1/reconciliation/run`, `/runs`, `/discrepancies`, and those three paths are listed **one by one**.
   A pattern such as `/api/v1/reconciliation/**` would be shorter, but would also match banking's internal paths if anyone ever
   routed that prefix to banking, and is the easy mistake to make.
2. The banking routes do not contain `/api/v1/reconciliation` at all.
3. A request that matches no route is a 404 problem+json from the gateway itself; it is never forwarded.

Tests (`GatewayRoutesTest.bankingInternalReconciliationEndpointsAreNotExposed`) check several variants (with a query string, with a
trailing slash, with `%2e%2e` path tricks) and assert that **no request reached the banking stub**.

This is a routing rule, not authentication. Anyone who can reach the services' own ports (8081, 8083) can still call them.

## Cross-cutting behaviour

**Correlation id.** `X-Correlation-Id` is taken from the request if it is 1-64 characters of `A-Z a-z 0-9 . _ -`, otherwise a UUID is
generated (an unsafe value is replaced, so nobody can forge log lines through the header). It is forwarded to the service
(which already uses it as its correlationId), returned in every response (also errors and 429s), written on every log line and
set as the `correlationId` tag of the gateway's trace span. `Idempotency-Key` and all other headers are forwarded untouched
(Spring Cloud Gateway removes only the hop-by-hop headers such as `Connection`).

**Authentication (Step 9A).** Every request needs `Authorization: Bearer <JWT>` except `POST /api/v1/auth/login`, `/actuator/**`, `/fallback/**` and CORS preflight. `JwtAuthGlobalFilter` checks the token (HS256, secret `PAYWATCH_JWT_SECRET`, same as banking-service) before the rate limiter: missing/invalid/expired = **401** problem body, a CUSTOMER on the reconciliation routes = **403**. The `Authorization` header is forwarded unchanged (banking verifies it again); `X-User-*` headers from the client are removed and the real `X-User-Id`, `X-User-Role`, `X-User-Customer-Id` are added from the token. Notifications only need a valid token (per-account ownership is not checked: known limit). Details: [security.md](security.md).

**Rate limiting.** Spring's `RequestRateLimiter` (token bucket in Redis), one bucket per client IP **and** route:

| Bucket | Applies to | Refill | Burst (bucket size) |
|---|---|---|---|
| transfers | `POST /api/v1/transfers` | 2 per second | 5 |
| login | `/api/v1/auth/**` | 5 per second | 10 |
| reads | every other route | 20 per second | 40 |

So a client can send 5 transfers at once, then 2 per second. The numbers are `gateway.rate-limit.*` in `application.yml`.
Over the limit: **429** `application/problem+json` with `Retry-After: 1`, `correlationId` and the usual `X-RateLimit-*` headers.
The route id is part of the Redis key on purpose (`RateLimitConfig`): otherwise both buckets would share one counter.
The client IP is the direct peer address. Behind a load balancer or a Docker port mapping all clients may look like one IP
(Docker Desktop shows the gateway the address of the Docker network). For a learning project that is acceptable; a real
deployment would use `X-Forwarded-For` from a trusted proxy.

**Timeouts.**
- Connect timeout **2 s**: a service that is not there is noticed quickly.
- Response timeout **45 s**: banking-service can wait up to 30 s for a database connection (Hikari) and then answers 503 itself. The gateway
  must not give up first and hide that answer, so 45 s = 30 s + margin.
- Circuit breaker time limit **50 s**, slightly longer than the response timeout, so the HTTP timeout fires first and the breaker sees the real error.
- Pooled connections are dropped after 10 s idle (Tomcat closes idle ones after 20 s); this avoids "connection reset" on a connection the service already closed.

**Circuit breaker (banking routes).** Resilience4j, one breaker named `banking` shared by both banking routes.
Window of 10 calls, decision after 5, opens at 50 % failures, stays open 10 s, then lets 3 probe calls through.
Only *failures to get an answer* count (connection refused, timeout). A normal HTTP error from banking (400, 409, 500 ...) is passed
through unchanged and never opens the breaker. When the call fails or the breaker is open the client gets:
`503` `application/problem+json`, title "Banking service unavailable", `Retry-After: 10`, `correlationId`.
For a POST /transfers the body says to retry with the **same** Idempotency-Key: a timeout does not tell whether the transfer happened.
There is deliberately **no automatic retry** of POSTs in the gateway.

**Other errors produced by the gateway** (all problem+json with `correlationId`): 404 no route, 502 connection cut by the service,
503 service unreachable (notification, reconciliation), 504 no answer in time.

**CORS.** Allowed origins `http://localhost:5173` and `http://localhost:3001`, methods GET/POST/OPTIONS, any request header
(so `Idempotency-Key` and `X-Correlation-Id` work), exposed response headers `X-Correlation-Id`, `Retry-After`, `Idempotent-Replay` (Step 8b: so the browser can tell a replay), `X-RateLimit-*`.
A preflight is answered by the gateway itself and is not counted against the rate limit. The services do not need CORS settings.

## Failure behaviour

| What fails | What the client sees | Notes |
|---|---|---|
| Redis down | **Requests are let through**, no rate limit | Fail open, like notification-service. Redis timeout is 500 ms (not Lettuce's 60 s). Metric `gateway_ratelimit_redis_unavailable_total`, WARN `event=RATE_LIMIT_REDIS_UNAVAILABLE` at most every 10 s, alert `GatewayRateLimiterWithoutRedis`. Spring itself also logs one ERROR with a stack trace per request while Redis is down. `/actuator/health` stays UP (the Redis health indicator is switched off). |
| banking-service down | 503 problem body (fallback) | Breaker opens after 5 failures, closes again after a successful probe. |
| notification / reconciliation down | 503 problem body from the gateway | No breaker on these routes. |
| a service closes the connection | 502 problem body | |
| a service is slower than 45 s | 504 problem body | |
| unknown path | 404 problem body | |

Verified (see the end of this file): the Redis case in a test (nothing listening on the Redis port) and on a real gateway process with
a wrong Redis port.

## Observability

- **Metrics** `/actuator/prometheus`, tag `application=api-gateway`: `spring_cloud_gateway_requests_seconds_*` with tags `routeId`,
  `httpStatusCode`, `outcome`; `gateway_ratelimit_redis_unavailable_total`; the usual `http_server_requests_*`, JVM and Netty metrics.
  Scrape targets are in **both** `infra/prometheus/prometheus.yml` (`host.docker.internal:8000`) and `prometheus-docker.yml` (`api-gateway:8000`).
  Dashboard "PayWatch Overview", row **API gateway**: requests per second by route and status, 429 per minute (and requests let through
  while Redis was down), average latency per route, 4xx/5xx per minute by status (includes the 404s with no route).
- **Tracing** to Jaeger (profile `local` and `docker`). The gateway server span is the root; its client span ("HTTP POST") is the parent of
  banking-service's server span, so one trace runs gateway -> banking -> outbox publish -> Kafka -> notification + reconciliation.
  Search in Jaeger: service `api-gateway`, tag `correlationId=<id>`. `/actuator` calls are not exported.
- **Logs** `C:\paywatch\logs\api-gateway.log`, same layout as the services:
  `2026-12-15 13:25:54.962 INFO  [gw-hand-1] [-] c.p.g.filter.CorrelationIdWebFilter - event=GATEWAY_REQUEST route=banking-transfer-create method=POST path=/api/v1/transfers status=201 durationMs=269`.
  (The second bracket is the eventId, which the gateway never has.) Other events: `GATEWAY_FALLBACK`, `GATEWAY_ERROR`, `RATE_LIMIT_REDIS_UNAVAILABLE`.
  Alloy reads it with `service=api-gateway`; the Alloy config and the two queries of the "PayWatch Logs" dashboard were widened from
  `.+-service` to `.+-service|api-gateway`. **Restart Alloy once** after pulling this step: `docker compose restart alloy` (and Grafana is picked up on its own).
  Actuator calls are logged at DEBUG, not INFO.

## Running it

Host-run (all services started with mvn, profile `local`):
```
mvn -pl api-gateway spring-boot:run -Dspring-boot.run.profiles=local
```
Needs paywatch-redis for rate limiting (works without it) and, for traces, paywatch-jaeger. Services in Docker, gateway on the host:
`set NOTIFICATION_URL=http://localhost:8182` first.

Container mode (compose profile `app`, see docs/docker.md):
```
cd infra
docker compose --profile app up -d --build
```
The gateway is `paywatch-api-gateway`, published on 8000, and waits for redis, banking, notification and reconciliation to be healthy.
Rebuild only it: `docker compose --profile app up -d --build api-gateway`.

### Load balancing across scaled notification-service instances

In container mode the notification route is `lb://notification-service`. `DnsServiceInstanceListSupplier` resolves the Docker DNS name on every
request (the JVM caches DNS for 5 s only, `ApiGatewayApplication`), treats each address as one instance, sorts them, and Spring Cloud LoadBalancer
rotates over them round robin. Scaling up or down is noticed within a few seconds. In host-run mode there is a single URL and nothing to balance.
Without this the route would use whichever single address the JVM resolved first.

## Tests

`mvn -pl api-gateway test` (needs Docker for a Redis container): routes with stub services (MockWebServer), the internal endpoints are
404 and never reach banking, correlation id created / kept / replaced / returned, `Idempotency-Key` and other headers forwarded, CORS,
429 with a problem body after a burst (with its own bucket for reads), Redis down = fail open, banking down = 503 fallback and breaker, 502 for a cut connection.

### Authentication tests (Step 9A)

`GatewayAuthTest`: missing, expired, tampered and garbage tokens are 401 and never reach a service; every protected route needs a token; login is public (and only `POST`), with its own stricter rate limit; reconciliation is 403 for a CUSTOMER and 200 for the ADMIN; the `Authorization` header arrives unchanged; spoofed `X-User-*` headers are removed and replaced by the real ones; CORS allows `Authorization` and the 401 carries the CORS headers. All other tests send an admin token.
