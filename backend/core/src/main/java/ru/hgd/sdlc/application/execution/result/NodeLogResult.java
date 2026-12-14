package ru.hgd.sdlc.application.execution.result;

public record NodeLogResult(
        String content,
        long offset,
        boolean running
) {}

