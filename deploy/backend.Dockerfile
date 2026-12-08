FROM gradle:8.8-jdk21 AS builder
WORKDIR /workspace

COPY backend/settings.gradle.kts backend/build.gradle.kts backend/gradlew backend/gradlew.bat ./
COPY backend/gradle ./gradle
COPY backend/src ./src

RUN chmod +x ./gradlew && ./gradlew --no-daemon clean bootJar -PskipFrontend=true

FROM eclipse-temurin:21-jre-noble AS backend-base

LABEL org.hgsdlc.auth-initialization="explicit-v1"
LABEL org.hgsdlc.ai-clarification="v1"

ENV HOME=/home/app
ENV SPRING_PROFILES_ACTIVE=prod

RUN useradd --create-home --uid 10001 --shell /bin/bash app \
    && install -d -o app -g app /app
WORKDIR /app
COPY --from=builder /workspace/build/libs/*.jar /app/app.jar
EXPOSE 8080

FROM backend-base AS api-runtime
ENV HGSDLC_APPLICATION_ROLE=api
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+UseContainerSupport"
USER app
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

FROM backend-base AS agent-runtime

ARG QWEN_CLI_VERSION=0.14.0
ARG NODE_VERSION=23.5.0
ENV DEBIAN_FRONTEND=noninteractive

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl bash git tini xz-utils \
    && arch="$(dpkg --print-architecture)" \
    && case "${arch}" in \
        amd64) node_arch='x64' ;; \
        arm64) node_arch='arm64' ;; \
        *) echo "Unsupported architecture: ${arch}" >&2; exit 1 ;; \
    esac \
    && curl -fsSLO "https://nodejs.org/dist/v${NODE_VERSION}/node-v${NODE_VERSION}-linux-${node_arch}.tar.xz" \
    && tar -xJf "node-v${NODE_VERSION}-linux-${node_arch}.tar.xz" -C /usr/local --strip-components=1 --no-same-owner \
    && rm -f "node-v${NODE_VERSION}-linux-${node_arch}.tar.xz" \
    && npm install -g "@qwen-code/qwen-code@${QWEN_CLI_VERSION}" \
    && npm cache clean --force \
    && rm -rf /var/lib/apt/lists/*

RUN mkdir -p /tmp/workspace /home/app/.qwen \
    && chown app:app /tmp/workspace /home/app/.qwen

COPY --chmod=755 deploy/backend-entrypoint.sh /app/backend-entrypoint.sh

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseContainerSupport"
USER app
ENTRYPOINT ["/usr/bin/tini", "--", "/app/backend-entrypoint.sh"]

FROM agent-runtime AS worker-runtime
ENV HGSDLC_APPLICATION_ROLE=worker

# Keep the combined runtime as the default for existing builds.
FROM agent-runtime AS runtime
