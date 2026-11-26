# Build the whole reactor, export the Felix runtime jar, run it on a plain JRE.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
RUN mvn -B -DskipTests -pl telemetry-app -am package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /src/telemetry-app/target/telemetry-app.jar /app/telemetry-app.jar
ENV TZ=UTC
EXPOSE 8080
ENTRYPOINT ["java", "-Duser.timezone=UTC", "-jar", "/app/telemetry-app.jar"]
