# Build the complete RagPOS distribution from the repository root:
#   docker build -t ragpos-build .
#
# The resulting image contains the standalone frontend and every backend JAR.
# Runtime orchestration is provided by compose.yaml, which runs each component
# with its own independently buildable image.

FROM node:22-alpine AS web-build

WORKDIR /workspace/web

COPY web/package.json web/package-lock.json ./
RUN npm ci

COPY web/ ./
ENV NEXT_TELEMETRY_DISABLED=1
RUN npm run build

FROM maven:3.9-eclipse-temurin-21 AS backend-build

WORKDIR /workspace/services

COPY services/api-gateway/pom.xml ./api-gateway/pom.xml
COPY services/authentication-service/pom.xml ./authentication-service/pom.xml
COPY services/inventory-service/pom.xml ./inventory-service/pom.xml
COPY services/order-service/pom.xml ./order-service/pom.xml
COPY services/report-service/pom.xml ./report-service/pom.xml
COPY services/rag-service/pom.xml ./rag-service/pom.xml
RUN for service_dir in */; do \
      mvn -B -f "$service_dir/pom.xml" dependency:go-offline; \
    done

COPY services/ ./
RUN for service_dir in */; do \
      mvn -B -f "$service_dir/pom.xml" clean package -DskipTests; \
    done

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
