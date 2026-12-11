package ru.hgd.sdlc.application.execution.result;

public record CommandResult(
        int exitCode,
        String stdout,
        String stderr,
        String stdoutPath,
        String stderrPath
) {}

