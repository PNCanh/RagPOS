# ==================================================
# BUILD
# ==================================================

FROM maven:3.9-eclipse-temurin-21 AS builder

WORKDIR /workspace

ARG SERVICE_NAME

RUN test -n "$SERVICE_NAME"

COPY services/${SERVICE_NAME}/pom.xml ./pom.xml

RUN mvn -B dependency:go-offline

COPY services/${SERVICE_NAME}/src ./src

RUN mvn -B clean package -DskipTests

# ==================================================
# RUNTIME
# ==================================================

FROM eclipse-temurin:21-jre AS runner

WORKDIR /app

COPY --from=builder /workspace/target/*.jar ./app.jar

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/app.jar"]