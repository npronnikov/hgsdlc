FROM gradle:8.8-jdk21 AS builder
WORKDIR /workspace

COPY backend/settings.gradle.kts backend/build.gradle.kts backend/gradlew backend/gradlew.bat ./
COPY backend/gradle ./gradle
COPY backend/core/build.gradle.kts ./core/
COPY backend/api/build.gradle.kts ./api/
COPY backend/worker/build.gradle.kts ./worker/
COPY backend/core/src ./core/src
COPY backend/api/src ./api/src
COPY backend/worker/src ./worker/src
COPY backend/src ./src

ARG HGSDLC_BUILD_COMMIT
RUN chmod +x ./gradlew \
    && ./gradlew --no-daemon clean bootJar -PskipFrontend=true "-PbuildCommit=${HGSDLC_BUILD_COMMIT}"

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
COPY --from=process-supervisor-builder --chown=0:0 --chmod=0555 \
    /workspace/process-supervisor/target/release/hgsdlc-process-supervisor /usr/local/bin/hgsdlc-process-supervisor
COPY --from=process-supervisor-builder --chown=0:0 \
    /out/licenses/ /usr/local/share/licenses/hgsdlc-process-supervisor/
ENV HGSDLC_APPLICATION_ROLE=worker

# Keep the combined runtime as the default for existing builds.
FROM worker-runtime AS runtime
ENV HGSDLC_APPLICATION_ROLE=standalone
