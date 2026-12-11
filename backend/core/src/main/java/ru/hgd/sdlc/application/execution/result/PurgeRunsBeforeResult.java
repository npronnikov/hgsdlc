package ru.hgd.sdlc.application.execution.result;

public record PurgeRunsBeforeResult(
        int candidateRunCount,
        int workspaceDirectoryCount,
        int protectedRunCount
) {
    public PurgeRunsBeforeResult(int candidateRunCount, int workspaceDirectoryCount) {
        this(candidateRunCount, workspaceDirectoryCount, 0);
    }
}
