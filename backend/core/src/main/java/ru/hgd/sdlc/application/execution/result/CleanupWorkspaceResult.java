package ru.hgd.sdlc.application.execution.result;

public record CleanupWorkspaceResult(
        int deletedRunCount,
        long bytesFreed,
        boolean skipped
) {
    public CleanupWorkspaceResult(int deletedRunCount, long bytesFreed) {
        this(deletedRunCount, bytesFreed, false);
    }
}
