# syntax=docker/dockerfile:1
# Charger simulator: plain Java 21 application, one image for all chargers (ADR 0012).
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 mvn -B -DskipTests -pl simulator -am package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/simulator/target/simulator.jar /app/simulator.jar
ENV TZ=UTC
ENTRYPOINT ["java", "-Duser.timezone=UTC", "-jar", "/app/simulator.jar"]
