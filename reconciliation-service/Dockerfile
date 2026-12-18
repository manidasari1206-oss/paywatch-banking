# syntax=docker/dockerfile:1.7
# Build from the repository root (the parent pom is needed):
#   docker build -f reconciliation-service/Dockerfile -t paywatch/reconciliation-service:local .
# docker compose does this for you (infra/docker-compose.yml, profile "app").

# ---- 1. build: Maven compiles the service; the jar is split into layers ----
FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /build
# The parent pom lists all four modules, so Maven needs every module's pom even to build one of them
COPY pom.xml ./
COPY banking-service/pom.xml banking-service/
COPY notification-service/pom.xml notification-service/
COPY reconciliation-service/pom.xml reconciliation-service/
COPY api-gateway/pom.xml api-gateway/
COPY reconciliation-service/src reconciliation-service/src
# The cache mount keeps ~/.m2 between builds: only the first build downloads dependencies
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -pl reconciliation-service -am -DskipTests package \
 && java -Djarmode=layertools -jar reconciliation-service/target/reconciliation-service-*.jar extract --destination /layers

# ---- 2. runtime: JRE only, no Maven, no sources ----
FROM eclipse-temurin:17-jre-alpine
RUN addgroup -S app && adduser -S -G app app
WORKDIR /app
# /app/logs is where the log files go; compose bind-mounts the host's logs folder here
RUN mkdir /app/logs && chown app:app /app/logs
# --chown on COPY (not a later "chown -R") so the files are not stored twice in the image.
# Least-changing layers first, so a code change only rebuilds the last (small) layer
COPY --from=build --chown=app:app /layers/dependencies/ ./
COPY --from=build --chown=app:app /layers/spring-boot-loader/ ./
COPY --from=build --chown=app:app /layers/snapshot-dependencies/ ./
COPY --from=build --chown=app:app /layers/application/ ./
USER app

# MaxRAMPercentage: the heap follows the container's memory limit instead of the host's RAM
ENV JAVA_OPTS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError -Duser.timezone=UTC" \
    SPRING_PROFILES_ACTIVE=docker \
    PAYWATCH_LOG_DIR=/app/logs
EXPOSE 8083
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=5 \
  CMD wget -q --spider http://localhost:8083/actuator/health || exit 1
# exec: the JVM becomes PID 1 and receives docker stop's SIGTERM (clean shutdown)
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher"]
