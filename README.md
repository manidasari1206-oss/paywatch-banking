# PayWatch Online Banking

A personal learning project (not production) for practising Kafka, Redis and Spring Boot microservices. It consists of a gateway, a banking service (customers, accounts, GL ledger, fund transfers, outbox), a notification service and a reconciliation service, each with its own Postgres database and communicating through Kafka events.

## Run commands
```
docker compose -f infra/docker-compose.yml up -d     # start Kafka, Postgres, Redis, Kafka UI
docker compose -f infra/docker-compose.yml ps        # check status
docker compose -f infra/docker-compose.yml down      # stop (data volume is kept)
```
Kafka UI: http://localhost:8080 | Kafka: localhost:9092 | Postgres: localhost:5432 | Redis: localhost:6379

## banking-service (port 8081)
```
mvn spring-boot:run -pl banking-service -Dspring-boot.run.profiles=local   # needs the docker compose stack up
mvn test -pl banking-service                                                # needs Docker (Testcontainers)
```
Swagger UI: http://localhost:8081/swagger-ui.html | Health: http://localhost:8081/actuator/health | Logging guide: `banking-service/LOGGING.md`
