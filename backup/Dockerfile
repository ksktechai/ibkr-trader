# Backs up the bots' data to Google Drive (docs/BACKUP.md). No broker code, no broker keys.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline || true
COPY src/ src/
RUN mvn -q -B package

FROM eclipse-temurin:21-jre
RUN mkdir -p /app/data
WORKDIR /app
COPY --from=build /src/target/quarkus-app/ /app/
# Runs as root inside the container, with every privilege removed except "read any file" (docker-compose.yml): the
# bots write their files as different users, and some only their owner may read.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-jar", "/app/quarkus-run.jar"]
