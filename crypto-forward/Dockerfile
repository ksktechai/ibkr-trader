# Simulates C2 on public prices (docs/CRYPTO-C2-FORWARD.md). No account, no key, no order code.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY crypto-research/src/main/ crypto-research/src/main/
COPY crypto-forward/ crypto-forward/
RUN cd crypto-forward && mvn -q -B package

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 1001 forward && mkdir -p /data && chown forward /data
WORKDIR /app
COPY --from=build /src/crypto-forward/target/crypto-forward.jar /app/crypto-forward.jar
COPY --from=build /src/crypto-forward/target/lib/ /app/lib/
USER forward
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-cp", "/app/crypto-forward.jar:/app/lib/*", "nz.co.ksktech.cryptoforward.Main"]
