# syntax=docker/dockerfile:1
# Build the whole reactor, export the Felix runtime jar, run it on a plain JRE.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
# The Maven repository is a BuildKit/buildah cache mount, so source-only changes do not re-download dependencies.
RUN --mount=type=cache,target=/root/.m2 mvn -B -DskipTests -pl telemetry-app -am package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/telemetry-app/target/telemetry-app.jar /app/telemetry-app.jar
ENV TZ=UTC
EXPOSE 8080
ENTRYPOINT ["java", "-Duser.timezone=UTC", "-jar", "/app/telemetry-app.jar"]
