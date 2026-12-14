package ru.hgd.sdlc.application.execution.command;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The accepted HUMAN_INPUT snapshot. File bytes live in run_input_files. */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OwnedGateInputCommand(
        int schemaVersion, UUID commandId, String kind, String status, UUID runId, UUID gateId, UUID attemptId,
        long expectedRunVersion, long expectedGateVersion, long expectedAttemptVersion, UUID actorId,
        Instant acceptedAt, String comment, UUID sourceId, List<FileRef> files
) {
    public OwnedGateInputCommand {
        files = List.copyOf(files);
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record FileRef(int fileNo, String artifactKey, String scope, String path, String workspacePath,
                          String targetScope, String repositoryAlias, String expectedPreviousSha, String sha256) {
        public FileRef {
            targetScope = targetScope == null ? "run" : targetScope;
        }
    }
}
