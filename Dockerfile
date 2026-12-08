FROM maven:3.9.6-eclipse-temurin-17 AS build
WORKDIR /app

COPY horrorlens/pom.xml ./pom.xml
COPY horrorlens/src ./src
RUN mvn clean package -DskipTests

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-Dserver.port=${PORT:8080}", "-jar", "app.jar"]