# syntax=docker/dockerfile:1

# Build from repo root: docker build -f server/Dockerfile .
# ── Stage 1: Build JAR ───────────────────────────────────────────────────────
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace

COPY server/mvnw server/mvnw.cmd server/pom.xml ./
COPY server/.mvn .mvn
RUN chmod +x mvnw && ./mvnw -B dependency:go-offline

COPY server/src src
RUN ./mvnw -B -DskipTests clean package

# ── Stage 2: Minimal Non-Root Runtime ────────────────────────────────────────
FROM eclipse-temurin:21-jre-alpine AS runtime

RUN addgroup -g 10001 -S gateway && adduser -u 10001 -S gateway -G gateway

WORKDIR /app
COPY --from=build --chown=10001:10001 /workspace/target/*.jar /app/app.jar
COPY --chown=10001:10001 docs/runbooks /app/docs/runbooks

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -Duser.timezone=UTC" \
    SERVER_PORT=8080

EXPOSE 8080
USER 10001:10001

HEALTHCHECK --interval=15s --timeout=3s --start-period=30s --retries=3 \
  CMD wget -qO- http://127.0.0.1:8080/actuator/health/readiness || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
