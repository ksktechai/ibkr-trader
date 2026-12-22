# Read-only Tiger Brokers option-chain collector (docs/TIGER.md). Places no orders.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src/ src/
RUN mvn -q -B package

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 1001 collector && mkdir -p /app/data/options && chown -R collector /app
WORKDIR /app
COPY --from=build --chown=collector /src/target/tiger-collector.jar /app/app.jar
COPY --from=build --chown=collector /src/target/lib/ /app/lib/
USER collector
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-cp", "/app/app.jar:/app/lib/*", "nz.co.ksktech.tiger.Main"]
