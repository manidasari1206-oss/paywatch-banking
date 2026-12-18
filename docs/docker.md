# Running the services in Docker (Step 6)

There are two ways to run the three services. Both use the same infrastructure containers and the same databases.

| | Host-run (default) | Container mode |
|---|---|---|
| How | `mvn spring-boot:run ...` or the IDE | `docker compose --profile app up -d --build` |
| Spring profile | `local` | `docker` |
| Reaches Postgres / Kafka / Redis / Jaeger as | `localhost:5432`, `localhost:9092`, ... | `postgres`, `kafka:29092`, `redis`, `jaeger` |
| Prometheus config | `prometheus.yml` | `prometheus-docker.yml` |
| Logs | `C:\paywatch\logs` (banking only with `-Dspring-boot.run.workingDirectory=C:/paywatch`) | `C:\paywatch\logs`, always |

Nothing about host-run changed. `docker compose up -d` (no profile) still starts only the infrastructure.

## Ports

| Container | Host port | Notes |
|---|---|---|
| banking-service | 8081 | same as host-run |
| reconciliation-service | 8083 | same as host-run |
| notification-service | **8182** (8183, 8184, 8185 for more instances) | not 8082: see "Scaling" |
| api-gateway | 8000 | Step 7: the single entry point, see docs/api-gateway.md. Routes to the three services by container name; notification through Docker DNS, so every scaled instance gets requests |
| ui | 3001 | Step 8: the web UI (nginx, static files); the browser calls the gateway on localhost:8000, see docs/ui.md |

Infrastructure ports are unchanged (Postgres 5432, Redis 6379, Kafka 9092, Kafka UI 8080, Grafana 3000, Prometheus 9090, Loki 3100, Alloy 12345, Jaeger 16686 and 4318).
**Stop the host-run services first** (including a host-run gateway on 8000): they hold 8081, 8083 and 8000, and they would join the same Kafka consumer groups.

## One-time setup

```powershell
cd C:\paywatch\infra
copy .env.example .env
```
`infra/.env` is git-ignored. It holds the Postgres password (`POSTGRES_PASSWORD`) and the Prometheus config choice. The postgres container and the three services read the password from it. The compose file stops with a clear message if the file is missing.
(Grafana's `admin`/`admin` login is still written in the compose file: it is a local-only learning setup.)

## Build and start everything

```powershell
cd C:\paywatch\infra
# 1. stop the host-run services (Ctrl+C in their terminals)
# 2. in infra\.env set:  PROMETHEUS_CONFIG=prometheus-docker.yml
docker compose --profile app up -d --build
```
- The first build takes about 3 minutes (Maven downloads dependencies; they are cached in a BuildKit cache mount, so later builds are much faster). The three images are about 400 MB.
- Each service takes 1 to 2 minutes to become healthy. Check with `docker compose --profile app ps`.
- Containers start only after Postgres, Kafka and Redis are healthy. reconciliation-service also waits for banking-service.

## Stop, logs, rebuild, reset

```powershell
docker compose --profile app stop banking-service notification-service reconciliation-service   # stop the three, infra keeps running
docker compose --profile app logs -f banking-service             # follow one service (console output)
docker compose --profile app up -d --build banking-service       # rebuild and restart ONE service after a code change
docker compose --profile app ps                                  # status and health
docker compose --profile app down                                # remove all containers (data volumes are kept)
docker compose --profile app down -v                             # ALSO delete the data: Postgres, Prometheus, Grafana, Loki, Alloy
```
- Log files are in `C:\paywatch\logs` (the containers write there through a bind mount), and are in Loki and Grafana as before.
- After `down -v`, Postgres starts empty and the databases are created again from `infra/init-databases.sql`. The accounts you created are gone.
- A Postgres volume keeps the password it was created with. If you change `POSTGRES_PASSWORD` in `.env` later, the services will fail to log in until you either put the old value back or reset the data with `down -v`.

## Switching between host-run and container mode

**To container mode:** stop the host-run services, set `PROMETHEUS_CONFIG=prometheus-docker.yml` in `infra\.env`, run `docker compose --profile app up -d --build`. Compose also recreates Prometheus with the new file.

**Back to host-run:**
```powershell
cd C:\paywatch\infra
docker compose --profile app stop banking-service notification-service reconciliation-service
# set PROMETHEUS_CONFIG=prometheus.yml in infra\.env
docker compose up -d prometheus
# then start the services with mvn as before
```
The databases, Kafka topics and offsets are shared, so you continue where the other mode stopped.
If Prometheus has the wrong config for the mode you are in, its targets show as down at http://localhost:9090/targets.

## How it is wired

- **Dockerfile per service** (`<service>/Dockerfile`, built from the repo root because of the parent pom): stage 1 is Maven; stage 2 is a small `eclipse-temurin:17-jre-alpine` with only the layered jar (dependencies, loader, snapshot dependencies, application: a code change rebuilds only the last small layer). Runs as the non-root user `app`. JVM flags: `-XX:MaxRAMPercentage=70` (heap follows the container's memory limit), `-XX:+ExitOnOutOfMemoryError` (a dead JVM is restarted by Docker instead of lingering). `.dockerignore` keeps `target`, `logs`, `.git`, IDE files and every `.env` out of the build.
- **`application-docker.yml`** in each service: host names are the container names. Kafka uses `kafka:29092`: the broker has two listeners, `EXTERNAL` (advertised as `localhost:9092`, for the host) and `INTERNAL` (`kafka:29092`, for containers such as Kafka UI and our services). That second listener already existed, so Kafka needed **no change** and host-run services and Kafka UI work as before. The DB password has no default in the file; it comes from `.env` through the compose `environment`.
- **Health:** `HEALTHCHECK` calls `/actuator/health`. Banking's health includes Redis, so with Redis stopped banking shows "unhealthy" (it keeps running).
- **Memory limits:** banking 640 MB, notification 512 MB, reconciliation 512 MB. Measured use: about 400, 270 and 230 MB. Docker Desktop here has only about 3.6 GB in total, so the whole stack is tight: stop Kafka UI or Grafana if you run short.

### Metrics
`prometheus-docker.yml` scrapes `banking-service:8081`, `reconciliation-service:8083`, `api-gateway:8000` (static names, so a stopped container shows as `up = 0` and fires `ServiceDown`) and `notification-service:8082` through DNS service discovery (every instance when scaled). The metric labels are the same, so the dashboards and alert rules work unchanged. One difference: for notification, if **all** its containers are gone the target disappears instead of showing `up = 0`, so `ServiceDown` does not fire for it.

### Tracing
The `docker` profile sends spans to `http://jaeger:4318/v1/traces`. Search in Jaeger as before.

### Logs: why a bind mount
The containers write the same log files, with the same format, into `C:\paywatch\logs` through the mount `../logs:/app/logs`. Alloy already reads that folder (`/var/log/paywatch`), so **Alloy, Loki, the dashboards and the labels needed no change** (the `service` label still comes from the file name). The alternative, Alloy reading Docker's container logs, would need the Docker socket mounted into Alloy and a second parsing pipeline, and the files would no longer be on disk. As a bonus, banking-service no longer needs `-Dspring-boot.run.workingDirectory`.

## Restart behaviour

`restart: unless-stopped` restarts a container that **crashes or exits on its own** (for example the JVM stops or runs out of memory). It does **not** restart one you stopped yourself: `docker stop` and `docker kill` both count as "stopped by the user" (checked: neither restarted it).
To see a restart, make the JVM exit from inside:
```powershell
docker exec paywatch-reconciliation-service kill 1
docker ps          # the container is back within seconds; "(health: starting)" for about 45 s, then healthy
```
(`kill 1` sends SIGTERM to the Java process, which is PID 1. It shuts down cleanly, exits, and Docker starts it again; I measured about 7 seconds until it was running again and 45 seconds until healthy.)
Restarts also come back after Docker itself restarts (a reboot), unless you stopped the container before.

## Scaling notification-service

```powershell
docker compose --profile app up -d --scale notification-service=2
```
What had to be different from the other two services:
- **No `container_name`.** A fixed name allows only one container.
- **No single fixed host port.** `8082:8082` can only be bound once, so the second instance would fail to start. The published port is the range `8182-8185:8082`: each instance gets the next free host port. (Not `8082-8085`: reconciliation uses 8083, and an instance could grab it.) Inside the network every instance still listens on 8082, which is what Prometheus uses.
- Prometheus uses DNS service discovery for it (see Metrics).

Result I measured: the group `notification-service` has 3 partitions of `transfers.completed`; with 2 instances, one gets two partitions (0 and 1) and the other gets one (2). With 3 instances it would be one each; a 4th would sit idle (more consumers than partitions). Each instance received events, and de-duplication by eventId still holds across instances (shared database).
In Kafka UI: Consumers, `notification-service`, tab "Members"/"Partitions" (or `kafka-consumer-groups.sh --describe --group notification-service`).

Limit: all instances append to the **same** `notification-service.log` through the mount. Lines were not mangled in my test, but two JVMs rolling the file at midnight would clash. Fine for a demo, not something to rely on.

## What I could not verify

- Grafana in container mode: I did not run it in the test stack (not enough RAM on this machine). It uses the same datasources and the same metric and log names, and I confirmed all three Prometheus targets, the Loki labels (`service`, `level`) and the Jaeger traces from the containers.
- Kafka UI showing the split: I checked it with the Kafka command line tool on the same broker data instead.
- Docker restart after a machine reboot.
