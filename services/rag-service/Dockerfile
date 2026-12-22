# syntax=docker/dockerfile:1
# Build from the repository root (compose: context ".", dockerfile services/rag-service/Dockerfile), like services/Dockerfile,
# plus the local embedding model. The runtime image is glibc-based: ONNX Runtime and the tokenizer have no musl build.
FROM maven:3.9-eclipse-temurin-21-alpine AS builder
WORKDIR /workspace
COPY services/rag-service/pom.xml ./pom.xml
COPY services/ragpos-common/pom.xml ./ragpos-common/pom.xml
COPY services/ragpos-common/src ./ragpos-common/src
COPY services/rag-service/src ./src
RUN --mount=type=cache,id=ragpos-maven,target=/root/.m2,sharing=locked \
    --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    --mount=type=secret,id=proxy_ca \
    set -eu; \
    if [ -f /run/secrets/proxy_ca ]; then \
      cp "$JAVA_HOME/lib/security/cacerts" /tmp/ragpos-build-cacerts; \
      keytool -importcert -noprompt -alias ragpos-build-proxy -file /run/secrets/proxy_ca -keystore /tmp/ragpos-build-cacerts -storepass changeit >/dev/null 2>&1; \
      export MAVEN_OPTS="${MAVEN_OPTS:-} -Djavax.net.ssl.trustStore=/tmp/ragpos-build-cacerts -Djavax.net.ssl.trustStorePassword=changeit"; \
    fi; \
    mvn -B -f ragpos-common/pom.xml install -DskipTests; \
    mvn -B clean package -DskipTests; \
    rm -f /tmp/ragpos-build-cacerts

# paraphrase-multilingual-MiniLM-L12-v2 (ONNX, int8), pinned to one revision and checked.
FROM alpine:3.22 AS model
ARG MODEL_REVISION=2c4055b12046f11709e9df2c122e59ffbdc2f900
ARG MODEL_URL=https://huggingface.co/Xenova/paraphrase-multilingual-MiniLM-L12-v2/resolve/${MODEL_REVISION}
WORKDIR /model
RUN set -eu; \
    wget -q -O model_quantized.onnx "$MODEL_URL/onnx/model_quantized.onnx"; \
    wget -q -O tokenizer.json "$MODEL_URL/tokenizer.json"; \
    printf '%s  %s\n' \
      66fc00f5f29afcaff34092e1bdd20008ca3918265a82fb9695a551e510cc4ebc model_quantized.onnx \
      b60b6b43406a48bf3638526314f3d232d97058bc93472ff2de930d43686fa441 tokenizer.json | sha256sum -c -

FROM eclipse-temurin:21-jre AS runner
# wget for the Compose readiness check.
RUN apt-get update && apt-get install -y --no-install-recommends wget && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=model /model ./models/paraphrase-multilingual-MiniLM-L12-v2
COPY --from=builder /workspace/target/*.jar ./app.jar
ENV RAG_EMBEDDING_MODEL_DIR=/app/models/paraphrase-multilingual-MiniLM-L12-v2
EXPOSE 8084
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
