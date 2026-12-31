package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.domain.execution.AcpProcessStatus;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record AcpRunProcess(
        UUID runId,
        String codingAgent,
        String command,
        Process process,
        AcpClientSideConnection connection,
        Path workspaceRoot,
        Instant startedAt,
        State state
) {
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
        final String launchModel;
        final String settingsHash;
        final List<Path> inputs;
        private volatile AcpProcessStatus status;
        private volatile Instant lastSeenAt;

        public State(AcpProcessStatus status, Instant lastSeenAt) {
            this(status, lastSeenAt, "");
        }

        State(AcpProcessStatus status, Instant lastSeenAt, String settingsHash) {
            this(status, lastSeenAt, settingsHash, List.of());
        }

        State(AcpProcessStatus status, Instant lastSeenAt, String settingsHash, List<Path> inputs) {
            this(status, lastSeenAt, settingsHash, inputs, null);
        }

        State(AcpProcessStatus status, Instant lastSeenAt, String settingsHash, List<Path> inputs, String launchModel) {
            this.launchModel = launchModel;
            this.inputs = List.copyOf(inputs);
            this.settingsHash = settingsHash;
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
