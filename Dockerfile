# syntax=docker/dockerfile:1.7

# Stage 1: Build React + Vite pastel enterprise frontend (exact pinned Node 20 LTS Alpine)
FROM node:20.19.0-alpine AS frontend-builder
WORKDIR /frontend
COPY src/frontend/package.json src/frontend/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY src/frontend/ ./
RUN npm run build

# Stage 2: Build Spring Boot 3.4.5 / Java 21 backend with embedded frontend static bundle
FROM maven:3.9.11-eclipse-temurin-21-alpine AS backend-builder
WORKDIR /backend
COPY src/backend/pom.xml ./
COPY src/backend/src ./src
COPY --from=frontend-builder /frontend/dist ./src/main/resources/static
RUN --mount=type=cache,target=/root/.m2 mvn -B -q package -DskipTests

# Stage 3: Minimal non-root JRE 21 production runtime (exact pinned Temurin JRE Alpine, zero apk installs)
FROM eclipse-temurin:21.0.6_7-jre-alpine AS runtime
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
