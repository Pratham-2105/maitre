# Build stage: compile with the Maven wrapper, so the image needs no Maven installed.
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY src/ src/
RUN ./mvnw -B -q package -DskipTests

# Run stage: only a JRE and the jar, running as a non-root user.
FROM eclipse-temurin:25-jre
WORKDIR /app
RUN useradd --system --uid 10001 maitre
COPY --from=build /src/target/maitre-gateway-0.0.1-SNAPSHOT.jar app.jar
USER maitre
EXPOSE 8080
ENTRYPOINT ["java", "-Duser.timezone=UTC", "-jar", "app.jar"]