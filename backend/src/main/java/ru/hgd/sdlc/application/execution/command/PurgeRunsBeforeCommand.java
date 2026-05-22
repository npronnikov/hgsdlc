package ru.hgd.sdlc.application.execution.command;

import java.time.Instant;

public record PurgeRunsBeforeCommand(
        Instant deleteBefore,
        boolean dryRun,
        String requestedBy
) {}
