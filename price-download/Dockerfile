# Downloads old prices for the small-cap history test (docs/PRICE-DOWNLOAD.md). No broker code, no broker keys.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline || true
COPY src/ src/
RUN mvn -q -B package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/target/price-download.jar /app/app.jar
COPY --from=build /src/target/lib/ /app/lib/
USER 1001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-cp", "/app/app.jar:/app/lib/*", "nz.co.ksktech.prices.Main"]
