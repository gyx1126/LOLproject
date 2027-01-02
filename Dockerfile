FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src/main src/main
RUN mvn -B -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre-jammy
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --create-home --uid 10001 replay \
    && install -d -o replay -g replay /app/data
WORKDIR /app
COPY --from=build /build/target/lol-replay-*.jar app.jar
USER replay
ENV SERVER_ADDRESS=0.0.0.0 REPLAY_FFMPEG=/usr/bin/ffmpeg
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=5s --start-period=60s --retries=6 CMD curl -fsS 'http://127.0.0.1:8080/api/replays?size=1' >/dev/null || exit 1
ENTRYPOINT ["java","-jar","app.jar"]
