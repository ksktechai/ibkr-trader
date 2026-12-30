# The independent watcher (docs/WATCHER.md). Only its own small program: no broker library, no Docker, no key inside.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml docker-compose.yml docker-compose.messages.yml ./
COPY src/ src/
# With all tests: an image that fails them is never built.
RUN mvn -q -B package

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10003 watcher && mkdir -p /own /control && chown watcher /own
COPY --from=build /src/target/watcher.jar /app/watcher.jar
USER watcher
ENTRYPOINT ["java", "-Xmx96m", "-cp", "/app/watcher.jar", "nz.co.ksktech.watcher.Main"]
