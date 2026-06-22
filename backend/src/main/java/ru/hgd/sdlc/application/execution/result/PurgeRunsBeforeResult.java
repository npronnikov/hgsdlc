package ru.hgd.sdlc.application.execution.result;

public record PurgeRunsBeforeResult(
        int candidateRunCount,
        int benchmarkReferenceCount,
        int workspaceDirectoryCount
) {}
