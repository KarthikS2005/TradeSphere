FROM eclipse-temurin:17-jdk-alpine AS build

WORKDIR /workspace
COPY src ./src
RUN mkdir -p /app/classes \
    && javac --release 17 -encoding UTF-8 -d /app/classes src/main/java/tradesphere/*.java

FROM eclipse-temurin:17-jre-alpine

WORKDIR /app
RUN addgroup -S tradesphere \
    && adduser -S -G tradesphere tradesphere \
    && mkdir -p /app/data \
    && chown -R tradesphere:tradesphere /app

COPY --from=build --chown=tradesphere:tradesphere /app/classes ./classes
COPY --chown=tradesphere:tradesphere frontend ./frontend

USER tradesphere
EXPOSE 5050 8080
ENTRYPOINT ["java", "-cp", "/app/classes", "tradesphere.TradeSphereServer", "5050", "8080"]
