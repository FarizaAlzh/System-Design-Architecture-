# Stage 1: build the jar with Maven (needs internet for dependencies)
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package

# Stage 2: small runtime image with only the jar
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/leaderboard-service-1.0.0.jar app.jar
EXPOSE 8080 9090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
