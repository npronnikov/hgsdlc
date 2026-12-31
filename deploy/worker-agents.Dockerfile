# Extend an already built worker. Keep the build context empty.
ARG WORKER_BASE=hgsdlc-worker-v2/worker-runtime:dev
FROM ${WORKER_BASE}

USER root
ARG CODEX_VERSION=0.166.0
ARG CODEX_ACP_VERSION=2.6.0
ARG CLAUDE_ACP_VERSION=0.117.0

RUN npm install --global --no-fund --no-audit --ignore-scripts \
      "@openai/codex@${CODEX_VERSION}" \
      "@agentclientprotocol/codex-acp@${CODEX_ACP_VERSION}" \
      "@agentclientprotocol/claude-agent-acp@${CLAUDE_ACP_VERSION}" \
    && npm cache clean --force

USER app
RUN codex --version && codex-acp --version && claude-agent-acp --version
