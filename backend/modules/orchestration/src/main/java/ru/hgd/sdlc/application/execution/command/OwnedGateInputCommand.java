package ru.hgd.sdlc.application.execution.command;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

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
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FileRef(int fileNo, String artifactKey, String scope, String path, String workspacePath,
                          String expectedPreviousSha, String sha256) {
        public FileRef(int fileNo, String artifactKey, String scope, String path, String workspacePath,
                String targetScope, String repositoryAlias, String expectedPreviousSha, String sha256) {
            this(fileNo, artifactKey, scope, path, workspacePath, expectedPreviousSha, sha256);
            if ((targetScope != null && !"run".equals(targetScope)) || repositoryAlias != null) {
                throw new IllegalArgumentException("Human Input requires a run-scope target");
            }
        }
    }
}
