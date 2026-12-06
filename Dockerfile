# syntax=docker/dockerfile:1.7

# Stage 1: Build React + Vite pastel enterprise frontend (pinned Node 20 LTS Alpine + multi-arch digest)
FROM node:20.19.0-alpine@sha256:8bda036ddd59ea51a23bc1a1035d3b5c614e72c01366d989f4120e8adca196d4 AS frontend-builder
WORKDIR /frontend
COPY src/frontend/package.json src/frontend/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY src/frontend/ ./
RUN npm run build

# Stage 2: Build Spring Boot 3.4.5 / Java 21 backend with embedded frontend static bundle (pinned Maven + Temurin 21 + digest)
FROM maven:3.9.11-eclipse-temurin-21-alpine@sha256:922927df2c662cdd47ddb116443d6bec4696cfae3de1a0ddac8fcc7b87ce61ae AS backend-builder
WORKDIR /backend
COPY src/backend/pom.xml ./
COPY src/backend/src ./src
# Compile main sources in parallel with frontend-builder (skip test compile/deps in prod image; tests run via `make test`)
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -T 1C -Dmaven.artifact.threads=16 -Dmaven.test.skip=true compile
COPY --from=frontend-builder /frontend/dist ./src/main/resources/static
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -Dmaven.test.skip=true package

# Stage 3: Minimal non-root JRE 21 production runtime (pinned Temurin JRE Alpine + digest, zero apk installs)
FROM eclipse-temurin:21.0.6_7-jre-alpine@sha256:4e9ab608d97796571b1d5bbcd1c9f430a89a5f03fe5aa6c093888ceb6756c502 AS runtime
RUN addgroup -S voiceguard \
    && adduser -S voiceguard -G voiceguard
WORKDIR /app
COPY --from=backend-builder /backend/target/voiceguard-backend-*.jar /app/app.jar
RUN chown -R voiceguard:voiceguard /app
USER voiceguard

EXPOSE 8080
HEALTHCHECK --interval=5s --timeout=3s --start-period=15s --retries=12 \
  CMD wget -qO- http://localhost:8080/actuator/health | grep -q '"status":"UP"' || exit 1

ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
