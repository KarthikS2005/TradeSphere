FROM maven:3.9.9-eclipse-temurin-17-alpine AS build

WORKDIR /workspace
COPY pom.xml ./
COPY src ./src
RUN mvn -B package

FROM eclipse-temurin:17-jre-alpine

WORKDIR /app
RUN addgroup -S tradesphere \
    && adduser -S -G tradesphere tradesphere \
    && mkdir -p /app/data \
    && chown -R tradesphere:tradesphere /app

COPY --from=build --chown=tradesphere:tradesphere /workspace/target/tradesphere.jar ./tradesphere.jar
COPY --chown=tradesphere:tradesphere frontend ./frontend

USER tradesphere
EXPOSE 5050 8080
ENTRYPOINT ["java", "-cp", "/app/tradesphere.jar", "tradesphere.TradeSphereServer", "5050", "8080"]
