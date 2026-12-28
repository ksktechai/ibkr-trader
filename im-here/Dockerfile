# "I'm here" (docs/IM-HERE.md). The same base as the bots, so nothing from anybody new; it runs no Java.
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
RUN useradd --system --uid 1001 imhere
COPY im-here.sh /im-here.sh
USER imhere
ENTRYPOINT ["bash", "/im-here.sh"]
