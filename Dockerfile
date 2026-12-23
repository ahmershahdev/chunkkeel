# syntax=docker/dockerfile:1
FROM maven:3.9.9-eclipse-temurin-21@sha256:3a4ab3276a087bf276f79cae96b1af04f53731bec53fb2e651aca79e4b10211e AS build
WORKDIR /build
COPY pom.xml ./
COPY src ./src
COPY llms.txt llms-full.txt ./
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre@sha256:29a28010cbba870b62ada5c495c258393aef8476c9ba886059de4901024bbd6b
WORKDIR /app
RUN apt-get update && apt-get upgrade -y --no-install-recommends \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system chunkkeel && useradd --system --gid chunkkeel --home-dir /app chunkkeel \
    && mkdir -p /app/data && chown -R chunkkeel:chunkkeel /app
COPY --from=build --chown=chunkkeel:chunkkeel /build/target/chunkkeel-0.1.1.jar /app/chunkkeel.jar
USER chunkkeel
ENV CHUNKKEEL_DATA=/app/data CHUNKKEEL_BIND=0.0.0.0
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/chunkkeel.jar"]
