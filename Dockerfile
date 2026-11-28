# Stage 1: Build React + TypeScript Frontend
FROM node:22-alpine AS frontend-builder
WORKDIR /app/frontend
COPY frontend/package*.json ./
RUN npm ci --silent
COPY frontend/ ./
RUN npm run build

# Stage 2: Build Executable Fat JAR
FROM maven:3.9-eclipse-temurin-21-alpine AS backend-builder
WORKDIR /app
COPY pom.xml ./
COPY src/ ./src/
COPY --from=frontend-builder /app/src/main/resources/public/ ./src/main/resources/public/
RUN mvn -q package -DskipTests

# Stage 3: Minimal Production Runtime
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=backend-builder /app/target/stock-market-simulator.jar app.jar
COPY config.properties ./config.properties
VOLUME ["/app/data"]
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=15s \
  CMD wget -q -O - http://localhost:8080/api/health || exit 1
ENTRYPOINT ["java", "-jar", "app.jar", "8080"]
