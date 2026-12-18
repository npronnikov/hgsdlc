package ru.hgd.sdlc.application.execution.command;

import java.time.Instant;

public record PurgeRunsBeforeCommand(
        Instant deleteBefore,
        boolean dryRun,
        String requestedBy,
        boolean includeBenchmarkRuns
) {
    public PurgeRunsBeforeCommand(Instant deleteBefore, boolean dryRun, String requestedBy) {
        this(deleteBefore, dryRun, requestedBy, false);
    }
}
