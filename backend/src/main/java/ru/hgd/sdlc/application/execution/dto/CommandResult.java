package ru.hgd.sdlc.application.execution.dto;

public record CommandResult(
        int exitCode,
        String stdout,
        String stderr,
        String stdoutPath,
        String stderrPath
) {}

