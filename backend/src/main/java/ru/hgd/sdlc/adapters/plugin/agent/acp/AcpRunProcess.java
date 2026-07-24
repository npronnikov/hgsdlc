package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.domain.execution.AcpProcessStatus;

import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

public record AcpRunProcess(
        UUID runId,
        String codingAgent,
        String command,
        Process process,
        AcpClientSideConnection connection,
        Path workspaceRoot,
        Instant startedAt,
        String mcpConfigFingerprint,
        State state
) {
    public AcpRunProcess(
            UUID runId,
            String codingAgent,
            String command,
            Process process,
            AcpClientSideConnection connection,
            Path workspaceRoot,
            Instant startedAt,
            State state
    ) {
        this(runId, codingAgent, command, process, connection, workspaceRoot, startedAt, "", state);
    }

    public AcpRunProcess {
        mcpConfigFingerprint = mcpConfigFingerprint == null ? "" : mcpConfigFingerprint;
    }

    public AcpProcessStatus status() {
        return state.status();
    }

    public Instant lastSeenAt() {
        return state.lastSeenAt();
    }

    public void mark(AcpProcessStatus status, Instant lastSeenAt) {
        state.mark(status, lastSeenAt);
    }

    public static final class State {
        private volatile AcpProcessStatus status;
        private volatile Instant lastSeenAt;

        public State(AcpProcessStatus status, Instant lastSeenAt) {
            this.status = status;
            this.lastSeenAt = lastSeenAt;
        }

        public AcpProcessStatus status() {
            return status;
        }

        public Instant lastSeenAt() {
            return lastSeenAt;
        }

        public void mark(AcpProcessStatus status, Instant lastSeenAt) {
            this.status = status;
            this.lastSeenAt = lastSeenAt;
        }
    }
}
