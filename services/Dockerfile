# syntax=docker/dockerfile:1
FROM maven:3.9-eclipse-temurin-21-alpine AS builder
WORKDIR /workspace
ARG SERVICE_NAME
RUN test -n "$SERVICE_NAME"
COPY services/${SERVICE_NAME}/pom.xml ./pom.xml
RUN --mount=type=cache,id=ragpos-maven,target=/root/.m2,sharing=locked \
    --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    --mount=type=secret,id=proxy_ca \
    set -eu; \
    if [ -f /run/secrets/proxy_ca ]; then \
      cp "$JAVA_HOME/lib/security/cacerts" /tmp/ragpos-build-cacerts; \
      keytool -importcert -noprompt -alias ragpos-build-proxy -file /run/secrets/proxy_ca -keystore /tmp/ragpos-build-cacerts -storepass changeit >/dev/null 2>&1; \
      export MAVEN_OPTS="${MAVEN_OPTS:-} -Djavax.net.ssl.trustStore=/tmp/ragpos-build-cacerts -Djavax.net.ssl.trustStorePassword=changeit"; \
    fi; \
    mvn -B dependency:go-offline; \
    rm -f /tmp/ragpos-build-cacerts

COPY services/${SERVICE_NAME}/src ./src
RUN --mount=type=cache,id=ragpos-maven,target=/root/.m2,sharing=locked \
    --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    --mount=type=secret,id=proxy_ca \
    set -eu; \
    if [ -f /run/secrets/proxy_ca ]; then \
      cp "$JAVA_HOME/lib/security/cacerts" /tmp/ragpos-build-cacerts; \
      keytool -importcert -noprompt -alias ragpos-build-proxy -file /run/secrets/proxy_ca -keystore /tmp/ragpos-build-cacerts -storepass changeit >/dev/null 2>&1; \
      export MAVEN_OPTS="${MAVEN_OPTS:-} -Djavax.net.ssl.trustStore=/tmp/ragpos-build-cacerts -Djavax.net.ssl.trustStorePassword=changeit"; \
    fi; \
    mvn -B clean package -DskipTests; \
    rm -f /tmp/ragpos-build-cacerts

FROM eclipse-temurin:21-jre-alpine AS runner
WORKDIR /app
COPY --from=builder /workspace/target/*.jar ./app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
