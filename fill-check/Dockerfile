# The check of the paper fills after the close (docs/FILL-CHECK.md). Built from the repository's folder: it needs lib/TwsApi.jar.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY lib/ lib/
RUN test -f lib/TwsApi.jar || (echo "lib/TwsApi.jar is missing" && exit 1) \
 && mvn -q -B install:install-file -Dfile=lib/TwsApi.jar -DgroupId=com.interactivebrokers -DartifactId=tws-api -Dversion=10.50.02 -Dpackaging=jar
COPY fill-check/ fill-check/
# With all tests: an image that fails them is never built.
RUN cd fill-check && mvn -q -B -Pibkr package

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10005 fillcheck && mkdir -p /own && chown fillcheck /own
COPY --from=build /src/fill-check/target/fill-check.jar /app/fill-check.jar
COPY --from=build /src/fill-check/target/lib/ /app/lib/
USER fillcheck
ENTRYPOINT ["java", "-Xmx192m", "-cp", "/app/fill-check.jar:/app/lib/*", "nz.co.ksktech.fillcheck.Main"]
