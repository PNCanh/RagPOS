# syntax=docker/dockerfile:1
# Build the complete RagPOS distribution from the repository root:
#   docker build -t ragpos-build .
#
# The resulting image contains the standalone frontend and every backend JAR.
# Runtime orchestration is provided by compose.yaml, which runs each component
# with its own independently buildable image.

FROM node:22-alpine AS web-build

WORKDIR /workspace/web

COPY web/package.json web/package-lock.json ./
RUN --mount=type=cache,id=ragpos-npm,target=/root/.npm \
    --mount=type=secret,id=proxy_ca \
    set -eu; \
    if [ -f /run/secrets/proxy_ca ]; then export NODE_EXTRA_CA_CERTS=/run/secrets/proxy_ca; fi; \
    npm ci --no-audit --no-fund

COPY web/ ./
ENV NEXT_TELEMETRY_DISABLED=1
RUN --mount=type=secret,id=proxy_ca \
    set -eu; \
    if [ -f /run/secrets/proxy_ca ]; then export NODE_EXTRA_CA_CERTS=/run/secrets/proxy_ca; fi; \
    npm run build

FROM maven:3.9-eclipse-temurin-21-alpine AS backend-build

WORKDIR /workspace/services

COPY services/api-gateway/pom.xml ./api-gateway/pom.xml
COPY services/authentication-service/pom.xml ./authentication-service/pom.xml
COPY services/inventory-service/pom.xml ./inventory-service/pom.xml
COPY services/order-service/pom.xml ./order-service/pom.xml
COPY services/report-service/pom.xml ./report-service/pom.xml
COPY services/rag-service/pom.xml ./rag-service/pom.xml
RUN --mount=type=cache,id=ragpos-maven,target=/root/.m2,sharing=locked \
    --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    --mount=type=secret,id=proxy_ca \
    set -eu; \
    if [ -f /run/secrets/proxy_ca ]; then \
      cp "$JAVA_HOME/lib/security/cacerts" /tmp/ragpos-build-cacerts; \
      keytool -importcert -noprompt -alias ragpos-build-proxy -file /run/secrets/proxy_ca -keystore /tmp/ragpos-build-cacerts -storepass changeit >/dev/null 2>&1; \
      export MAVEN_OPTS="${MAVEN_OPTS:-} -Djavax.net.ssl.trustStore=/tmp/ragpos-build-cacerts -Djavax.net.ssl.trustStorePassword=changeit"; \
    fi; \
    for service_dir in */; do mvn -B -f "$service_dir/pom.xml" dependency:go-offline; done; \
    rm -f /tmp/ragpos-build-cacerts


COPY services/ ./
RUN --mount=type=cache,id=ragpos-maven,target=/root/.m2,sharing=locked \
    --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    --mount=type=secret,id=proxy_ca \
    set -eu; \
    if [ -f /run/secrets/proxy_ca ]; then \
      cp "$JAVA_HOME/lib/security/cacerts" /tmp/ragpos-build-cacerts; \
      keytool -importcert -noprompt -alias ragpos-build-proxy -file /run/secrets/proxy_ca -keystore /tmp/ragpos-build-cacerts -storepass changeit >/dev/null 2>&1; \
      export MAVEN_OPTS="${MAVEN_OPTS:-} -Djavax.net.ssl.trustStore=/tmp/ragpos-build-cacerts -Djavax.net.ssl.trustStorePassword=changeit"; \
    fi; \
    for service_dir in */; do mvn -B -f "$service_dir/pom.xml" clean package -DskipTests; done; \
    rm -f /tmp/ragpos-build-cacerts


FROM alpine:3.22 AS full-build

WORKDIR /ragpos

COPY --from=web-build /workspace/web/.next/standalone ./web
COPY --from=web-build /workspace/web/.next/static ./web/.next/static
COPY --from=web-build /workspace/web/public ./web/public
COPY --from=backend-build /workspace/services/api-gateway/target/*.jar ./services/api-gateway/
COPY --from=backend-build /workspace/services/authentication-service/target/*.jar ./services/authentication-service/
COPY --from=backend-build /workspace/services/inventory-service/target/*.jar ./services/inventory-service/
COPY --from=backend-build /workspace/services/order-service/target/*.jar ./services/order-service/
COPY --from=backend-build /workspace/services/report-service/target/*.jar ./services/report-service/
COPY --from=backend-build /workspace/services/rag-service/target/*.jar ./services/rag-service/

CMD ["sh", "-c", "find /ragpos -type f -maxdepth 4 -print"]
