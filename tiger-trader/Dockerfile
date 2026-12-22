# Tiger Brokers PAPER options trader (docs/TIGER-TRADER.md). Refuses to run on a live account.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src/ src/
RUN mvn -q -B package

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 1001 trader && mkdir -p /app/data/tiger-trader && chown -R trader /app
WORKDIR /app
COPY --from=build --chown=trader /src/target/tiger-trader.jar /app/app.jar
COPY --from=build --chown=trader /src/target/lib/ /app/lib/
USER trader
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-cp", "/app/app.jar:/app/lib/*", "nz.co.ksktech.tigertrader.Main"]
