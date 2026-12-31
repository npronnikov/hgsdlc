ARG NODE_VERSION=23.5.0

FROM gradle:8.8-jdk21 AS gradle-toolchain

FROM gradle-toolchain AS builder
WORKDIR /workspace

COPY backend/settings.gradle.kts backend/build.gradle.kts backend/gradlew backend/gradlew.bat ./
COPY backend/gradle ./gradle
COPY backend/shared-kernel/build.gradle.kts ./shared-kernel/
COPY backend/modules/identity/build.gradle.kts ./modules/identity/
COPY backend/modules/projects/build.gradle.kts ./modules/projects/
COPY backend/modules/evaluation/execution/build.gradle.kts ./modules/evaluation/execution/
COPY backend/modules/evaluation/workflow/build.gradle.kts ./modules/evaluation/workflow/
COPY backend/modules/evaluation/build.gradle.kts ./modules/evaluation/
COPY backend/modules/integrations/build.gradle.kts ./modules/integrations/
COPY backend/modules/catalog/build.gradle.kts ./modules/catalog/
COPY backend/modules/catalog/authoring/build.gradle.kts ./modules/catalog/authoring/
COPY backend/modules/assistant/build.gradle.kts ./modules/assistant/
COPY backend/modules/user-audit-api/build.gradle.kts ./modules/user-audit-api/
COPY backend/modules/user-audit/build.gradle.kts ./modules/user-audit/
COPY backend/database-schema/build.gradle.kts ./database-schema/
COPY backend/runtime-composition/build.gradle.kts ./runtime-composition/
COPY backend/event-stream/build.gradle.kts ./event-stream/
COPY backend/control-plane/build.gradle.kts ./control-plane/
COPY backend/worker/build.gradle.kts ./worker/
COPY backend/standalone/build.gradle.kts ./standalone/
COPY backend/modules/scheduling/build.gradle.kts ./modules/scheduling/
COPY backend/modules/scheduling/receiver/build.gradle.kts ./modules/scheduling/receiver/
COPY backend/modules/configuration/build.gradle.kts ./modules/configuration/
COPY backend/modules/orchestration-api/build.gradle.kts ./modules/orchestration-api/
COPY backend/modules/orchestration/build.gradle.kts ./modules/orchestration/
COPY backend/modules/http-streaming/build.gradle.kts ./modules/http-streaming/
COPY backend/modules/runtime-settings/build.gradle.kts ./modules/runtime-settings/
COPY backend/modules/orchestration/execution/build.gradle.kts ./modules/orchestration/execution/
COPY backend/shared-kernel/build.gradle.kts ./shared-kernel/
COPY backend/modules/notifications-api/build.gradle.kts ./modules/notifications-api/
COPY backend/modules/notifications/build.gradle.kts ./modules/notifications/
COPY backend/modules/analytics-api/build.gradle.kts ./modules/analytics-api/
COPY backend/modules/analytics/observability/build.gradle.kts ./modules/analytics/observability/
COPY backend/modules/analytics/build.gradle.kts ./modules/analytics/
COPY backend/modules/analytics-metrics/build.gradle.kts ./modules/analytics-metrics/
COPY backend/app-resources ./app-resources
COPY backend/shared-kernel/src ./shared-kernel/src
COPY backend/modules/identity/src ./modules/identity/src
COPY backend/modules/projects/src ./modules/projects/src
COPY backend/modules/evaluation/execution/src ./modules/evaluation/execution/src
COPY backend/modules/evaluation/workflow/src ./modules/evaluation/workflow/src
COPY backend/modules/evaluation/src ./modules/evaluation/src
COPY backend/modules/integrations/src ./modules/integrations/src
COPY backend/modules/catalog/src ./modules/catalog/src
COPY backend/modules/catalog/authoring/src ./modules/catalog/authoring/src
COPY backend/modules/assistant/src ./modules/assistant/src
COPY backend/modules/user-audit-api/src ./modules/user-audit-api/src
COPY backend/modules/user-audit/src ./modules/user-audit/src
COPY backend/database-schema/src ./database-schema/src
COPY backend/runtime-composition/src ./runtime-composition/src
COPY backend/event-stream/src ./event-stream/src
COPY backend/control-plane/src ./control-plane/src
COPY backend/worker/src ./worker/src
COPY backend/modules/scheduling/src ./modules/scheduling/src
COPY backend/modules/scheduling/receiver/src ./modules/scheduling/receiver/src
COPY backend/modules/configuration/src ./modules/configuration/src
COPY backend/modules/orchestration-api/src ./modules/orchestration-api/src
COPY backend/modules/orchestration/src ./modules/orchestration/src
COPY backend/modules/http-streaming/src ./modules/http-streaming/src
COPY backend/modules/runtime-settings/src ./modules/runtime-settings/src
COPY backend/modules/orchestration/execution/src ./modules/orchestration/execution/src
COPY backend/shared-kernel/src ./shared-kernel/src
COPY backend/modules/notifications-api/src ./modules/notifications-api/src
COPY backend/modules/notifications/src ./modules/notifications/src
COPY backend/modules/analytics-api/src ./modules/analytics-api/src
COPY backend/modules/analytics/observability/src ./modules/analytics/observability/src
COPY backend/modules/analytics/src ./modules/analytics/src
COPY backend/modules/analytics-metrics/src ./modules/analytics-metrics/src

ARG HGSDLC_BUILD_COMMIT

# BuildKit keeps /root/.gradle and /root/.npm on the build host between builds: the wrapper,
# dependencies and unchanged compile outputs are reused instead of being downloaded and rebuilt
# in every image build. sharing=locked serializes the stages that share the Gradle home.
FROM builder AS control-plane-builder
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    ./gradlew --no-daemon --build-cache :control-plane:bootJar -PskipFrontend=true "-PbuildCommit=${HGSDLC_BUILD_COMMIT}"

FROM builder AS worker-builder
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    ./gradlew --no-daemon --build-cache :worker:bootJar -PskipFrontend=true "-PbuildCommit=${HGSDLC_BUILD_COMMIT}"

FROM node:${NODE_VERSION}-bookworm-slim AS frontend-toolchain

FROM builder AS standalone-builder
COPY backend/standalone/src ./standalone/src
COPY --from=frontend-toolchain /usr/local/bin/node /usr/local/bin/node
COPY --from=frontend-toolchain /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/npm
COPY frontend/package.json frontend/package-lock.json frontend/index.html frontend/tsconfig*.json frontend/vite.config.ts /frontend/
COPY frontend/public /frontend/public
COPY frontend/src /frontend/src
RUN --mount=type=cache,target=/root/.gradle,sharing=locked --mount=type=cache,target=/root/.npm \
    ln -s /usr/local/lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \
    && ./gradlew --no-daemon --build-cache :standalone:bootJar "-PbuildCommit=${HGSDLC_BUILD_COMMIT}" \
    && set -- standalone/build/libs/human-guided-sdlc-*.jar \
    && test "$#" -eq 1 \
    && test -f "$1" \
    && install -D -m 0644 "$1" /out/standalone.jar

# Build for the target image architecture. Bookworm's glibc is compatible with Noble's.
FROM rust:1.84.0-bookworm@sha256:e6e40c05cfe7dd55ad13794333d31b6d0818f0c6086876e7dc65871e6c8c0b21 AS process-supervisor-builder
WORKDIR /workspace/process-supervisor

COPY native/process-supervisor/Cargo.toml native/process-supervisor/Cargo.lock ./
COPY native/process-supervisor/src ./src
COPY native/process-supervisor/LICENSE-zeroshot native/process-supervisor/UPSTREAM.md ./

RUN cargo build --locked --release \
    && install -d /out/licenses \
    && install -m 0444 LICENSE-zeroshot UPSTREAM.md /out/licenses/ \
    && test -d "${CARGO_HOME:?}/registry/src" \
    && for crate in "${CARGO_HOME}"/registry/src/*/*; do \
        for notice in "${crate}"/LICENSE* "${crate}"/NOTICE* "${crate}"/COPYING* "${crate}"/UNLICENSE; do \
            if [ -f "${notice}" ]; then \
                install -D -m 0444 "${notice}" "/out/licenses/$(basename "${crate}")/$(basename "${notice}")" || exit 1; \
            fi; \
        done; \
    done

FROM eclipse-temurin:21-jre-noble AS backend-base

ARG HGSDLC_BUILD_COMMIT
LABEL org.opencontainers.image.revision="${HGSDLC_BUILD_COMMIT}"
LABEL org.hgsdlc.auth-initialization="explicit-v1"
LABEL org.hgsdlc.ai-clarification="v1"

ENV HGSDLC_IMAGE_RUNTIME=true
ENV HOME=/home/app
ENV SPRING_PROFILES_ACTIVE=prod

RUN useradd --create-home --uid 10001 --shell /bin/bash app \
    && install -d -o app -g app /app
WORKDIR /app
EXPOSE 8080

FROM backend-base AS control-plane-runtime
RUN apt-get update \
    && apt-get install -y --no-install-recommends git ca-certificates \
    && rm -rf /var/lib/apt/lists/*
COPY --from=control-plane-builder /workspace/control-plane/build/libs/hgsdlc-control-plane.jar /app/app.jar
ENV HGSDLC_APPLICATION_ROLE=api
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+UseContainerSupport"
USER app
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

FROM maven:3.9.11-eclipse-temurin-21-noble AS maven-toolchain

FROM eclipse-temurin:21-jdk-noble AS worker-tools

ARG HGSDLC_BUILD_COMMIT
ARG QWEN_CLI_VERSION=0.33.1
ARG NODE_VERSION
LABEL org.opencontainers.image.revision="${HGSDLC_BUILD_COMMIT}"
LABEL org.hgsdlc.auth-initialization="explicit-v1"
LABEL org.hgsdlc.ai-clarification="v1"

ENV SPRING_PROFILES_ACTIVE=prod
ENV DEBIAN_FRONTEND=noninteractive
WORKDIR /app
EXPOSE 8080

COPY --from=gradle-toolchain /opt/gradle /opt/gradle
COPY --from=maven-toolchain /usr/share/maven /usr/share/maven

RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates curl bash git openssh-client tini unzip xz-utils \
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
    && rm -rf /var/lib/apt/lists/* \
    && ln -s /opt/gradle/bin/gradle /usr/local/bin/gradle \
    && ln -s /usr/share/maven/bin/mvn /usr/local/bin/mvn \
    && useradd --create-home --uid 10001 --shell /bin/bash app \
    && install -d -o app -g app /app /tmp/workspace /home/app/.qwen

COPY --chmod=755 deploy/backend-entrypoint.sh /app/backend-entrypoint.sh
COPY --from=process-supervisor-builder --chown=0:0 --chmod=0555 \
    /workspace/process-supervisor/target/release/hgsdlc-process-supervisor /usr/local/bin/hgsdlc-process-supervisor
COPY --from=process-supervisor-builder --chown=0:0 \
    /out/licenses/ /usr/local/share/licenses/hgsdlc-process-supervisor/

ENV HGSDLC_IMAGE_RUNTIME=true
ENV HOME=/home/app
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseContainerSupport"
USER app
ENTRYPOINT ["/usr/bin/tini", "--", "/app/backend-entrypoint.sh"]

FROM worker-tools AS worker-runtime
EXPOSE 8081
COPY --from=worker-builder /workspace/worker/build/libs/hgsdlc-worker.jar /app/app.jar
ENV HGSDLC_APPLICATION_ROLE=worker

# Keep the combined runtime as the default for existing builds.
FROM worker-tools AS runtime
COPY --from=standalone-builder /out/standalone.jar /app/app.jar
ENV HGSDLC_APPLICATION_ROLE=standalone
