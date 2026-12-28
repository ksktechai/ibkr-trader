# ---- build ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY lib/ lib/
ARG TWS_API_VERSION=10.50.02
RUN test -f lib/TwsApi.jar || (echo "lib/TwsApi.jar missing - see README 'IBKR API jar'" && exit 1) \
 && mvn -q -B install:install-file -Dfile=lib/TwsApi.jar -DgroupId=com.interactivebrokers \
      -DartifactId=tws-api -Dversion=${TWS_API_VERSION} -Dpackaging=jar
COPY pom.xml .
RUN mvn -q -B -Pibkr dependency:go-offline || true
COPY src/ src/
RUN mvn -q -B -Pibkr package -Dtws-api.version=${TWS_API_VERSION}

# ---- run ----
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
RUN useradd --system --uid 10001 --home /app trader && mkdir -p /app/data && chown trader /app/data
WORKDIR /app
COPY --from=build --chown=trader /src/target/quarkus-app/ /app/
USER trader
ENV TRADER_DATA_DIR=/app/data QUARKUS_HTTP_HOST=0.0.0.0 TZ=America/New_York
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-jar", "/app/quarkus-run.jar"]
