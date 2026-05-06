package ru.hgd.sdlc.application.execution.dto;

public record NodeLogResult(
        String content,
        long offset,
        boolean running
) {}

